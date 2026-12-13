package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.FileToJdbcHarnessMigrator;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.TenantContext;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Embedded SQLite default store bootstrap, automatic idempotent File->SQLite lossless migration,
 * and idle WAL checkpoint / incremental-vacuum maintenance coordinator for local {@code ai4j-cli}
 * workspaces (D4, Guardrail #2).
 */
public final class LocalSqliteStoreBootstrap {

    public static final String SYS_PROP_STORE_MODE = "ai4j.harness.store.mode";
    public static final String ENV_STORE_MODE = "AI4J_HARNESS_STORE_MODE";
    public static final String SYS_PROP_SQLITE_DIR = "ai4j.harness.sqlite.dir";
    public static final String ENV_SQLITE_DIR = "AI4J_HARNESS_SQLITE_DIR";
    public static final String SYS_PROP_SQLITE_PATH = "ai4j.harness.sqlite.path";
    public static final String ENV_SQLITE_PATH = "AI4J_HARNESS_SQLITE_PATH";

    public static final String MODE_SQLITE = "sqlite";
    public static final String MODE_FILE = "file";
    public static final String MODE_CUSTOM = "custom";
    public static final String MIGRATION_MARKER_FILE = "sqlite-migration-receipt.json";

    interface LegacyMigrator {
        FileToJdbcHarnessMigrator.MigrationReport migrate(Path legacyStoreDir,
                                                          SqliteHarnessDataSource dataSource,
                                                          String harnessId);
    }

    private static final LegacyMigrator DEFAULT_MIGRATOR = new LegacyMigrator() {
        @Override
        public FileToJdbcHarnessMigrator.MigrationReport migrate(Path legacyStoreDir,
                                                                 SqliteHarnessDataSource dataSource,
                                                                 String harnessId) {
            return FileToJdbcHarnessMigrator.migrate(
                    legacyStoreDir,
                    dataSource,
                    HarnessSqlDialect.SQLITE,
                    TenantContext.DEFAULT_TENANT_ID,
                    harnessId,
                    false,
                    true
            );
        }
    };

    private LocalSqliteStoreBootstrap() {
    }

    public static String deriveWorkspaceId(String scopeKey) {
        String normalized = scopeKey == null ? "default" : scopeKey.replace('\\', '/').trim();
        if (normalized.isEmpty()) {
            normalized = "default";
        }
        return "ws-" + Integer.toHexString(normalized.toLowerCase(Locale.ROOT).hashCode());
    }

    public static String deriveWorkspaceId(Path workspacePath) {
        if (workspacePath == null) {
            return deriveWorkspaceId("default");
        }
        return deriveWorkspaceId(workspacePath.toAbsolutePath().normalize().toString().replace('\\', '/'));
    }

    public static Path resolveDatabasePath(String scopeKey) {
        String explicitPath = firstNonBlank(System.getProperty(SYS_PROP_SQLITE_PATH), System.getenv(ENV_SQLITE_PATH));
        if (explicitPath != null) {
            return Paths.get(explicitPath).toAbsolutePath().normalize();
        }
        String workspaceId = deriveWorkspaceId(scopeKey);
        String customDir = firstNonBlank(System.getProperty(SYS_PROP_SQLITE_DIR), System.getenv(ENV_SQLITE_DIR));
        if (customDir != null) {
            return Paths.get(customDir).toAbsolutePath().normalize()
                    .resolve(workspaceId)
                    .resolve("harness.db");
        }
        return SqliteHarnessStoreFactory.defaultDatabasePath(workspaceId);
    }

    public static Path resolveDatabasePath(Path workspacePath) {
        if (workspacePath == null) {
            return resolveDatabasePath("default");
        }
        return resolveDatabasePath(workspacePath.toAbsolutePath().normalize().toString().replace('\\', '/'));
    }

    public static boolean isLegacyFileModeRequested() {
        String raw = firstNonBlank(System.getProperty(SYS_PROP_STORE_MODE), System.getenv(ENV_STORE_MODE));
        if (raw == null) {
            return false;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return MODE_FILE.equals(lower) || "legacy".equals(lower) || "json".equals(lower);
    }

    public static boolean hasLegacyFileLedger(Path legacyStoreDir) {
        if (legacyStoreDir == null || !Files.isDirectory(legacyStoreDir)) {
            return false;
        }
        return Files.isRegularFile(legacyStoreDir.resolve("state.json"))
                || Files.isRegularFile(legacyStoreDir.resolve("events.jsonl"))
                || Files.isRegularFile(legacyStoreDir.resolve("journal.jsonl"))
                || Files.isRegularFile(legacyStoreDir.resolve("entities.json"));
    }

    public static boolean hasSqliteLedger(Path workspacePath) {
        if (workspacePath == null) {
            return false;
        }
        Path dbPath = resolveDatabasePath(workspacePath);
        return dbPath != null && Files.isRegularFile(dbPath);
    }

    public static BootstrapResult openForWorkspace(Path workspacePath) {
        Path normalized = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        String scopeKey = normalized.toString().replace('\\', '/');
        Path legacyDir = normalized.resolve(".ai4j").resolve("harness");
        return openLocalStore(legacyDir, scopeKey, null);
    }

    public static BootstrapResult openLocalStore(Path legacyStoreDir, String scopeKey, HarnessStore customStore) {
        return openLocalStore(legacyStoreDir, scopeKey, customStore, DEFAULT_MIGRATOR);
    }

    static BootstrapResult openLocalStore(Path legacyStoreDir,
                                          String scopeKey,
                                          HarnessStore customStore,
                                          LegacyMigrator migrator) {
        String workspaceId = deriveWorkspaceId(scopeKey);
        String harnessId = workspaceId;
        if (customStore != null) {
            return new BootstrapResult(customStore, null, null, null, workspaceId, harnessId, MODE_CUSTOM,
                    false, false, null);
        }
        if (isLegacyFileModeRequested()) {
            FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                    .directory(legacyStoreDir)
                    .harnessId(harnessId)
                    .build());
            return new BootstrapResult(fileStore, null, null, null, workspaceId, harnessId, MODE_FILE,
                    false, false, null);
        }

        LegacyMigrator effectiveMigrator = migrator == null ? DEFAULT_MIGRATOR : migrator;
        Path dbPath = resolveDatabasePath(scopeKey);
        Path parent = dbPath.getParent();
        Path markerPath = parent == null
                ? dbPath.resolveSibling(MIGRATION_MARKER_FILE)
                : parent.resolve(MIGRATION_MARKER_FILE);

        SqliteHarnessDataSource dataSource = SqliteHarnessStoreFactory.createDataSource(dbPath);
        boolean cleanupUnverifiedDb = false;
        try {
            JdbcHarnessStore sqliteStore = JdbcHarnessStore.builder()
                    .dataSource(dataSource)
                    .dialect(HarnessSqlDialect.SQLITE)
                    .tenantId(TenantContext.DEFAULT_TENANT_ID)
                    .harnessId(harnessId)
                    .requireTenantContext(false)
                    .autoInitializeSchema(true)
                    .autoMigrateLegacyState(true)
                    .build();

            boolean migratedOnThisOpen = false;
            boolean migratedFromLegacy = false;
            Map<String, Object> receipt = readMigrationReceipt(markerPath);
            if (receipt != null && Boolean.FALSE.equals(receipt.get("verified"))) {
                receipt = null;
            }
            if (receipt != null) {
                migratedFromLegacy = Boolean.TRUE.equals(receipt.get("migrated"));
            } else if (hasLegacyFileLedger(legacyStoreDir) && isSqliteStoreEmpty(sqliteStore)) {
                cleanupUnverifiedDb = true;
                FileToJdbcHarnessMigrator.MigrationReport report = effectiveMigrator.migrate(
                        legacyStoreDir, dataSource, harnessId);
                if (report == null || !report.isVerified()) {
                    String details = (report == null || report.getVerificationErrors() == null
                            || report.getVerificationErrors().isEmpty())
                            ? "round-trip verification returned verified=false"
                            : String.join("; ", report.getVerificationErrors());
                    throw new HarnessStoreException(
                            "Legacy File->SQLite migration failed round-trip verification for "
                                    + legacyStoreDir + " -> " + dbPath
                                    + " (migration receipt not written; retry remains enabled): " + details);
                }
                cleanupUnverifiedDb = false;
                receipt = buildReceiptMap(legacyStoreDir, dbPath, report);
                writeMigrationReceiptAtomically(markerPath, receipt);
                migratedOnThisOpen = report.isMigrated();
                migratedFromLegacy = report.isMigrated();
            }

            return new BootstrapResult(sqliteStore, dataSource, dbPath, markerPath, workspaceId, harnessId,
                    MODE_SQLITE, migratedFromLegacy, migratedOnThisOpen, receipt);
        } catch (RuntimeException ex) {
            dataSource.close();
            if (cleanupUnverifiedDb) {
                deleteSqliteArtifactsQuietly(dbPath);
            }
            throw ex;
        }
    }

    private static void deleteSqliteArtifactsQuietly(Path dbPath) {
        if (dbPath == null) {
            return;
        }
        deleteQuietly(dbPath);
        Path name = dbPath.getFileName();
        if (name != null) {
            deleteQuietly(dbPath.resolveSibling(name.toString() + "-wal"));
            deleteQuietly(dbPath.resolveSibling(name.toString() + "-shm"));
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    private static boolean isSqliteStoreEmpty(JdbcHarnessStore store) {
        long headSeq = store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<Long>() {
            @Override
            public Long execute(HarnessIncrementalStore.ReadContext ctx) {
                return Long.valueOf(ctx.currentHeadSeq());
            }
        }).longValue();
        if (headSeq > 0L) {
            return false;
        }
        return store.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, null, null).isEmpty()
                && store.listEntitiesByType(HarnessEntityIndex.TYPE_WORK, null, null).isEmpty();
    }

    private static Map<String, Object> buildReceiptMap(Path legacyStoreDir, Path dbPath, FileToJdbcHarnessMigrator.MigrationReport report) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("migrated", Boolean.valueOf(report.isMigrated())); m.put("verified", Boolean.valueOf(report.isVerified()));
        m.put("dialect", report.getDialect()); m.put("sourceDirectory", legacyStoreDir.toAbsolutePath().normalize().toString());
        m.put("databasePath", dbPath.toAbsolutePath().normalize().toString()); m.put("sourceHarnessId", report.getSourceHarnessId());
        m.put("targetHarnessId", report.getHarnessId()); m.put("sourceTasks", Integer.valueOf(report.getSourceTasks()));
        m.put("sourceWorks", Integer.valueOf(report.getSourceWorks())); m.put("sourceExecutions", Integer.valueOf(report.getSourceExecutions()));
        m.put("sourceEntities", Integer.valueOf(report.getSourceEntities())); m.put("insertedEntities", Integer.valueOf(report.getInsertedEntities()));
        m.put("sourceEvents", Integer.valueOf(report.getSourceEvents())); m.put("insertedEvents", Integer.valueOf(report.getInsertedEvents()));
        m.put("sourceWriterEpoch", Long.valueOf(report.getSourceWriterEpoch())); m.put("migratedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        return m;
    }

    private static Map<String, Object> readMigrationReceipt(Path markerPath) {
        if (markerPath == null || !Files.isRegularFile(markerPath)) return null;
        try {
            String raw = new String(Files.readAllBytes(markerPath), StandardCharsets.UTF_8);
            return CliJson.parseObjectOrNull(raw) == null ? null : HarnessJson.parseMap(raw);
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    private static void writeMigrationReceiptAtomically(Path markerPath, Map<String, Object> receipt) {
        if (markerPath == null || receipt == null) return;
        try {
            Path parent = markerPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path fileName = markerPath.getFileName();
            if (fileName == null) return;
            Path tmp = markerPath.resolveSibling(fileName.toString() + ".tmp");
            Files.write(tmp, CliJson.toPrettyJsonBytes(receipt));
            try { Files.move(tmp, markerPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException atomicUnsupported) { Files.move(tmp, markerPath, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException ignored) { }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        return (b != null && !b.trim().isEmpty()) ? b.trim() : null;
    }

    public static final class BootstrapResult implements Closeable {
        private final HarnessStore store;
        private final SqliteHarnessDataSource sqliteDataSource;
        private final Path databasePath;
        private final Path migrationMarkerPath;
        private final String workspaceId;
        private final String harnessId;
        private final String storageMode;
        private final boolean migratedFromLegacyFile;
        private final boolean migratedOnThisOpen;
        private final Map<String, Object> migrationReceipt;

        private final AtomicLong maintenanceRunCount = new AtomicLong(0L);
        private volatile long lastMaintenanceAtEpochMs = 0L;
        private volatile SqliteHarnessDataSource.MaintenanceReport lastMaintenanceReport;
        private volatile String lastMaintenanceError;

        BootstrapResult(HarnessStore store,
                        SqliteHarnessDataSource sqliteDataSource,
                        Path databasePath,
                        Path migrationMarkerPath,
                        String workspaceId,
                        String harnessId,
                        String storageMode,
                        boolean migratedFromLegacyFile,
                        boolean migratedOnThisOpen,
                        Map<String, Object> migrationReceipt) {
            this.store = store;
            this.sqliteDataSource = sqliteDataSource;
            this.databasePath = databasePath;
            this.migrationMarkerPath = migrationMarkerPath;
            this.workspaceId = workspaceId;
            this.harnessId = harnessId;
            this.storageMode = storageMode;
            this.migratedFromLegacyFile = migratedFromLegacyFile;
            this.migratedOnThisOpen = migratedOnThisOpen;
            this.migrationReceipt = migrationReceipt == null
                    ? null
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(migrationReceipt));
        }

        public HarnessStore harnessStore() { return store; }
        public SqliteHarnessDataSource getSqliteDataSource() { return sqliteDataSource; }
        public Path getDatabasePath() { return databasePath; }
        public Path getMigrationMarkerPath() { return migrationMarkerPath; }
        public String getWorkspaceId() { return workspaceId; }
        public String getHarnessId() { return harnessId; }
        public String getStorageMode() { return storageMode; }
        public boolean isSqlite() { return MODE_SQLITE.equals(storageMode) && sqliteDataSource != null; }
        public boolean isMigratedFromLegacyFile() { return migratedFromLegacyFile; }
        public boolean isMigratedOnThisOpen() { return migratedOnThisOpen; }
        public Map<String, Object> getMigrationReceipt() { return migrationReceipt; }

        public Map<String, Object> runMaintenance() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            if (sqliteDataSource == null || sqliteDataSource.isClosed()) {
                out.put("ok", Boolean.TRUE);
                out.put("performed", Boolean.FALSE);
                out.put("mode", storageMode);
                return out;
            }
            try {
                SqliteHarnessDataSource.MaintenanceReport report = sqliteDataSource.checkpointAndVacuum();
                this.lastMaintenanceReport = report;
                this.lastMaintenanceAtEpochMs = System.currentTimeMillis();
                this.lastMaintenanceError = null;
                long runs = this.maintenanceRunCount.incrementAndGet();
                out.put("ok", Boolean.TRUE);
                out.put("performed", Boolean.TRUE);
                out.put("maintenanceRunCount", Long.valueOf(runs));
                out.put("lastMaintenanceAtEpochMs", Long.valueOf(lastMaintenanceAtEpochMs));
                out.put("report", reportToMap(report));
                out.put("databaseSizeBytes", Long.valueOf(fileSizeQuietly(databasePath)));
                out.put("walSizeBytes", Long.valueOf(fileSizeQuietly(siblingPath(databasePath, "-wal"))));
                return out;
            } catch (RuntimeException ex) {
                this.lastMaintenanceError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                out.put("ok", Boolean.FALSE);
                out.put("performed", Boolean.FALSE);
                out.put("error", this.lastMaintenanceError);
                return out;
            }
        }

        public Map<String, Object> statusSnapshot() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("mode", storageMode);
            String dialect = MODE_FILE.equals(storageMode) ? "FILE" : "CUSTOM";
            if (store instanceof JdbcHarnessStore && ((JdbcHarnessStore) store).getDialect() != null) {
                dialect = ((JdbcHarnessStore) store).getDialect().name();
            } else if (isSqlite()) {
                dialect = HarnessSqlDialect.SQLITE.name();
            }
            out.put("dialect", dialect);
            out.put("workspaceId", workspaceId);
            out.put("harnessId", harnessId);
            out.put("sqlite", Boolean.valueOf(isSqlite()));
            if (databasePath != null) {
                out.put("databasePath", databasePath.toString());
                out.put("exists", Boolean.valueOf(Files.isRegularFile(databasePath)));
                out.put("databaseSizeBytes", Long.valueOf(fileSizeQuietly(databasePath)));
                Path wal = siblingPath(databasePath, "-wal");
                Path shm = siblingPath(databasePath, "-shm");
                out.put("walSizeBytes", Long.valueOf(fileSizeQuietly(wal)));
                out.put("shmExists", Boolean.valueOf(shm != null && Files.isRegularFile(shm)));
                out.put("journalMode", lastMaintenanceReport != null && lastMaintenanceReport.getJournalMode() != null
                        ? lastMaintenanceReport.getJournalMode() : "wal");
                out.put("autoVacuumMode", Integer.valueOf(lastMaintenanceReport != null
                        ? lastMaintenanceReport.getAutoVacuumMode() : 2));
            }
            out.put("migratedFromLegacyFile", Boolean.valueOf(migratedFromLegacyFile));
            out.put("migratedOnThisOpen", Boolean.valueOf(migratedOnThisOpen));
            if (migrationMarkerPath != null) {
                out.put("migrationMarkerPath", migrationMarkerPath.toString());
            }
            if (migrationReceipt != null) {
                out.put("migrationReceipt", new LinkedHashMap<String, Object>(migrationReceipt));
            }
            out.put("maintenanceRunCount", Long.valueOf(maintenanceRunCount.get()));
            out.put("lastMaintenanceAtEpochMs", Long.valueOf(lastMaintenanceAtEpochMs));
            if (lastMaintenanceReport != null) {
                out.put("lastMaintenanceReport", reportToMap(lastMaintenanceReport));
            }
            if (lastMaintenanceError != null) {
                out.put("lastMaintenanceError", lastMaintenanceError);
            }
            return out;
        }

        @Override
        public void close() { if (sqliteDataSource != null && !sqliteDataSource.isClosed()) { sqliteDataSource.close(); } }

        private static Map<String, Object> reportToMap(SqliteHarnessDataSource.MaintenanceReport r) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("journalMode", r.getJournalMode()); m.put("autoVacuumMode", Integer.valueOf(r.getAutoVacuumMode()));
            m.put("checkpointBusy", Integer.valueOf(r.getCheckpointBusy())); m.put("walLogFrames", Integer.valueOf(r.getWalLogFrames()));
            m.put("walCheckpointedFrames", Integer.valueOf(r.getWalCheckpointedFrames()));
            return m;
        }

        private static Path siblingPath(Path dbPath, String suffix) {
            if (dbPath == null) return null;
            Path name = dbPath.getFileName();
            return name == null ? null : dbPath.resolveSibling(name.toString() + suffix);
        }

        private static long fileSizeQuietly(Path file) {
            if (file == null || !Files.isRegularFile(file)) return 0L;
            try { return Files.size(file); } catch (IOException ignored) { return 0L; }
        }
    }
}
