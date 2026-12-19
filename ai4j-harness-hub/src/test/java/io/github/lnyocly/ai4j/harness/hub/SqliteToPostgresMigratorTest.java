package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessRelationSpec;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WatermarkRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerSendRequest;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.sqlite.SQLiteConfig;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Unit and live PostgreSQL integration tests for {@link SqliteToPostgresMigrator}
 * and {@link JdbcToPostgresMigrator}.
 */
public class SqliteToPostgresMigratorTest {

    private static final String APP_ROLE = "ai4j_sqlite_mig_app";
    private static final String APP_PASS = "ai4j_sqlite_mig_pass";

    private static Path ephemeralPgDir;
    private static Path pgBinDir;
    private static boolean ownsCluster;
    private static String pgJdbcUrlWithSchema;
    private static String testSchema;
    private static DataSource adminDs;
    private static DataSource appPgDs;
    private static String skipReason;

    @BeforeClass
    public static void setUpPostgresIfAvailable() throws Exception {
        String externalUrl = trimToNull(System.getenv("AI4J_TEST_PG_URL"));
        if (externalUrl != null) {
            String adminUser = firstNonBlank(System.getenv("AI4J_TEST_PG_USER"), "postgres");
            String adminPass = System.getenv("AI4J_TEST_PG_PASSWORD");
            adminDs = buildPgDataSource(externalUrl, adminUser, adminPass, null);
            prepareSchemaAndAppRole(externalUrl, adminUser, adminPass);
            return;
        }
        pgBinDir = resolvePgBinDir();
        if (pgBinDir == null) {
            skipReason = "Skipping live PostgreSQL SQLite->PG migration test: set AI4J_TEST_PG_BIN or AI4J_TEST_PG_URL.";
            return;
        }
        ephemeralPgDir = Files.createTempDirectory("ai4j-sqlite-pg-mig-");
        int port = findFreePort();
        Path logFile = ephemeralPgDir.resolve("postgres.log");
        runProcess(Arrays.asList(
                executablePath(pgBinDir, "initdb"),
                "-D", ephemeralPgDir.toString(),
                "-U", "postgres",
                "-A", "trust",
                "--encoding=UTF8",
                "--no-locale"
        ), "initdb");
        String confAppend = "\nlisten_addresses = '127.0.0.1'\n"
                + "port = " + port + "\n"
                + "fsync = off\n"
                + "synchronous_commit = off\n"
                + "full_page_writes = off\n"
                + "max_connections = 50\n";
        Files.write(ephemeralPgDir.resolve("postgresql.auto.conf"), confAppend.getBytes(StandardCharsets.UTF_8));
        runProcess(Arrays.asList(
                executablePath(pgBinDir, "pg_ctl"),
                "-D", ephemeralPgDir.toString(),
                "-l", logFile.toString(),
                "-w", "-t", "30", "start"
        ), "pg_ctl start");
        ownsCluster = true;
        String jdbcUrl = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        adminDs = buildPgDataSource(jdbcUrl, "postgres", "", null);
        prepareSchemaAndAppRole(jdbcUrl, "postgres", "");
    }

    @AfterClass
    public static void tearDownPostgres() {
        if (adminDs != null && testSchema != null && !ownsCluster) {
            try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + testSchema + " CASCADE");
            } catch (Exception ignored) {
                // Best effort cleanup.
            }
        }
        if (ownsCluster && pgBinDir != null && ephemeralPgDir != null) {
            try {
                runProcess(Arrays.asList(
                        executablePath(pgBinDir, "pg_ctl"),
                        "-D", ephemeralPgDir.toString(),
                        "-m", "immediate", "-w", "stop"
                ), "pg_ctl stop");
            } catch (Exception ignored) {
                // Best effort shutdown.
            }
        }
        deleteRecursively(ephemeralPgDir);
    }

    @Test
    public void cliShouldParseFromSqliteFlagAndProperty() {
        HarnessHubCliArgs subcmd = HarnessHubCliArgs.parse(new String[]{
                "migrate",
                "--from-sqlite", "/home/dev/.ai4j/workspaces/ws-alpha/harness.db",
                "--to-pg", "jdbc:postgresql://127.0.0.1:5432/ai4j",
                "--pg-user", "ai4j_app",
                "--pg-password", "pg-secret",
                "--dry-run"
        });
        Assert.assertTrue(subcmd.isMigrateMode());
        Assert.assertEquals("/home/dev/.ai4j/workspaces/ws-alpha/harness.db",
                subcmd.getMigrationOptions().getFromSqlite());
        Assert.assertNull(subcmd.getMigrationOptions().getFromH2());
        Assert.assertTrue(subcmd.getMigrationOptions().isDryRun());

        HarnessHubCliArgs propMode = HarnessHubCliArgs.parse(new String[]{
                "--ai4j.harness.hub.migrate.enabled=true",
                "--ai4j.harness.hub.migrate.from-sqlite=jdbc:sqlite:/tmp/local/harness.db",
                "--ai4j.harness.hub.migrate.to-pg=jdbc:postgresql://localhost:5432/hub"
        });
        Assert.assertTrue(propMode.isMigrateMode());
        Assert.assertEquals("jdbc:sqlite:/tmp/local/harness.db",
                propMode.getMigrationOptions().getFromSqlite());
    }

    @Test
    public void normalizeSqliteSourcePathShouldHandleRawPathsAndJdbcUrls() {
        Path raw = SqliteToPostgresMigrator.normalizeSqliteSourcePath("target/tmp-sqlite/harness.db");
        Assert.assertTrue(raw.isAbsolute());
        Assert.assertTrue(raw.toString().endsWith("harness.db"));

        Path jdbcUrl = SqliteToPostgresMigrator.normalizeSqliteSourcePath(
                "jdbc:sqlite:" + raw.toString().replace('\\', '/') + "?journal_mode=WAL");
        Assert.assertEquals(raw, jdbcUrl);

        try {
            SqliteToPostgresMigrator.normalizeSqliteSourcePath("jdbc:sqlite::memory:");
            Assert.fail("Expected :memory: source to be rejected");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("file-backed"));
        }
    }

    @Test
    public void inspectSourceShouldInspectEmbeddedSqliteAndRejectWrongDialect() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-sqlite-inspect-");
        Path dbFile = tempDir.resolve("harness.db");
        Path nativeDir = tempDir.resolve("native");
        try {
            try (SqliteHarnessDataSource sqliteDs = new SqliteHarnessDataSource(dbFile, nativeDir)) {
                populateMultiTenantSqlite(sqliteDs);
            }

            SqliteToPostgresMigrator migrator = new SqliteToPostgresMigrator();
            JdbcToPostgresMigrator.SourceInspection inspection = migrator.inspectFile(dbFile);
            Assert.assertEquals(HarnessSqlDialect.SQLITE, inspection.getSourceDialect());
            Assert.assertEquals(Arrays.asList("tenant-alpha", "tenant-beta"), inspection.getTenants());
            Assert.assertTrue(inspection.getExistingTables().contains("ai4j_harness_heads"));
            Assert.assertTrue(inspection.getExistingTables().contains("ai4j_harness_entities"));
            Assert.assertTrue(inspection.getExistingTables().contains("ai4j_harness_events"));
            Assert.assertTrue(inspection.getExistingTables().contains("ai4j_harness_leases"));
            Assert.assertTrue(inspection.getExistingTables().contains("ai4j_harness_relations"));
            Assert.assertTrue(inspection.getTotalRows() >= 20L);
            Assert.assertTrue(inspection.getRowCountsByTable().get("ai4j_harness_entities").longValue() >= 8L);

            // Reject H2 source when using SqliteToPostgresMigrator
            HikariConfig h2Cfg = new HikariConfig();
            h2Cfg.setJdbcUrl("jdbc:h2:mem:sqlite_mig_reject_" + UUID.randomUUID().toString().replace("-", "")
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
            h2Cfg.setUsername("sa");
            h2Cfg.setPassword("");
            try (HikariDataSource h2Ds = new HikariDataSource(h2Cfg)) {
                try {
                    migrator.inspectSource(h2Ds);
                    Assert.fail("Expected SqliteToPostgresMigrator to reject H2 DataSource");
                } catch (IllegalArgumentException expected) {
                    Assert.assertTrue(expected.getMessage().contains("SQLite"));
                }
            }

            // Reject simultaneous --from-h2 and --from-sqlite
            try {
                new JdbcToPostgresMigrator().migrate(H2ToPostgresMigrationOptions.builder()
                        .fromH2("jdbc:h2:mem:both")
                        .fromSqlite(dbFile.toString())
                        .toPostgres("jdbc:postgresql://127.0.0.1:5432/ai4j")
                        .build());
                Assert.fail("Expected conflict when both fromH2 and fromSqlite are set");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("not both"));
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void missingOrDirectorySqliteSourceShouldFailClosedWithoutCreatingFiles() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-sqlite-missing-src-");
        try {
            Path missingParent = tempDir.resolve("nonexistent-subdir");
            Path missingDb = missingParent.resolve("typo-harness.db");
            SqliteToPostgresMigrator sqliteMigrator = new SqliteToPostgresMigrator();
            JdbcToPostgresMigrator jdbcMigrator = new JdbcToPostgresMigrator();

            // 1. inspectFile on missing path must throw IllegalArgumentException and create nothing on disk
            try {
                sqliteMigrator.inspectFile(missingDb);
                Assert.fail("Expected missing SQLite file to fail inspectFile");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("does not exist"));
            }
            Assert.assertFalse("Missing parent dir must not be created by inspectFile", Files.exists(missingParent));
            Assert.assertFalse("Missing db file must not be created by inspectFile", Files.exists(missingDb));

            // 2. SqliteToPostgresMigrator.migrate on missing path must throw IllegalArgumentException and create nothing
            try {
                sqliteMigrator.migrate(missingDb, "jdbc:postgresql://127.0.0.1:5432/unused", "u", "p", true);
                Assert.fail("Expected missing SQLite file to fail SqliteToPostgresMigrator.migrate");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("does not exist"));
            }
            Assert.assertFalse("Missing parent dir must not be created by migrate", Files.exists(missingParent));
            Assert.assertFalse("Missing db file must not be created by migrate", Files.exists(missingDb));

            // 3. JdbcToPostgresMigrator (--from-sqlite jdbc:sqlite:...) on missing path must fail closed
            try {
                jdbcMigrator.migrate(H2ToPostgresMigrationOptions.builder()
                        .fromSqlite("jdbc:sqlite:" + missingDb.toString().replace('\\', '/'))
                        .toPostgres("jdbc:postgresql://127.0.0.1:5432/unused")
                        .dryRun(true)
                        .build());
                Assert.fail("Expected missing --from-sqlite path to fail JdbcToPostgresMigrator.migrate");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("does not exist"));
            }
            Assert.assertFalse("Missing parent dir must not be created by JdbcToPostgresMigrator",
                    Files.exists(missingParent));
            Assert.assertFalse("Missing db file must not be created by JdbcToPostgresMigrator",
                    Files.exists(missingDb));

            // 3b. CLI (--from-sqlite) on missing file inside existing directory must exit non-zero and create nothing
            Path missingCliDb = tempDir.resolve("missing-cli-source.db");
            HarnessHubCliArgs cliArgs = HarnessHubCliArgs.parse(new String[]{
                    "migrate",
                    "--from-sqlite", missingCliDb.toString(),
                    "--to-pg", "jdbc:postgresql://127.0.0.1:5432/unused",
                    "--dry-run"
            });
            Assert.assertTrue(cliArgs.isMigrateMode());
            int cliExitCode = HarnessHubApplication.executeMigrationCli(cliArgs.getMigrationOptions());
            Assert.assertNotEquals("CLI must return non-zero exit code for missing --from-sqlite path",
                    0, cliExitCode);
            Assert.assertFalse("Missing db file must not be created by CLI", Files.exists(missingCliDb));
            Assert.assertFalse("WAL sidecar must not be created by CLI",
                    Files.exists(tempDir.resolve("missing-cli-source.db-wal")));
            Assert.assertFalse("SHM sidecar must not be created by CLI",
                    Files.exists(tempDir.resolve("missing-cli-source.db-shm")));

            // 4. Directory path must be rejected for both inspectFile and migrate
            try {
                sqliteMigrator.inspectFile(tempDir);
                Assert.fail("Expected directory path to fail inspectFile");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("regular file"));
            }
            try {
                sqliteMigrator.migrate(tempDir, "jdbc:postgresql://127.0.0.1:5432/unused", "u", "p", true);
                Assert.fail("Expected directory path to fail migrate");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("regular file"));
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void inspectFileShouldNotMutateNonWalSqliteJournalMode() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-sqlite-nonwal-inspect-");
        try {
            Path dbFile = tempDir.resolve("nonwal.db");
            String rawUrl = "jdbc:sqlite:" + dbFile.toString().replace('\\', '/');
            SQLiteConfig rawCfg = new SQLiteConfig();
            try (Connection conn = rawCfg.createConnection(rawUrl); Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=DELETE");
                st.execute("CREATE TABLE ai4j_harness_heads ("
                        + "tenant_id VARCHAR(128) NOT NULL, harness_id VARCHAR(255) NOT NULL, "
                        + "schema_version INTEGER NOT NULL DEFAULT 2, state_version BIGINT NOT NULL DEFAULT 0, "
                        + "head_seq BIGINT NOT NULL DEFAULT 0, writer_epoch BIGINT NOT NULL DEFAULT 0, "
                        + "holder_node_id VARCHAR(255), epoch_acquired_at BIGINT NOT NULL DEFAULT 0, "
                        + "legacy_migrated_at BIGINT, updated_at BIGINT NOT NULL DEFAULT 0, "
                        + "PRIMARY KEY (tenant_id, harness_id))");
                st.execute("INSERT INTO ai4j_harness_heads (tenant_id, harness_id, schema_version, state_version, "
                        + "head_seq, writer_epoch, epoch_acquired_at, updated_at) "
                        + "VALUES ('tenant-delete', 'default', 2, 1, 0, 0, 0, 1000)");
                try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals("delete", rs.getString(1).toLowerCase());
                }
            }

            byte[] bytesBeforeInspect = Files.readAllBytes(dbFile);

            SqliteToPostgresMigrator migrator = new SqliteToPostgresMigrator();
            JdbcToPostgresMigrator.SourceInspection inspection = migrator.inspectFile(dbFile);
            Assert.assertEquals(HarnessSqlDialect.SQLITE, inspection.getSourceDialect());
            Assert.assertEquals(Collections.singletonList("tenant-delete"), inspection.getTenants());
            Assert.assertEquals(1L, inspection.getTotalRows());
            Assert.assertArrayEquals("inspectFile must not mutate non-WAL SQLite file bytes",
                    bytesBeforeInspect, Files.readAllBytes(dbFile));

            // Verify journal_mode stayed DELETE and no -wal/-shm sidecars were created
            try (Connection conn = rawCfg.createConnection(rawUrl); Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals("delete", rs.getString(1).toLowerCase());
            }
            Assert.assertFalse("WAL sidecar must not be created by inspectFile",
                    Files.exists(tempDir.resolve("nonwal.db-wal")));
            Assert.assertFalse("SHM sidecar must not be created by inspectFile",
                    Files.exists(tempDir.resolve("nonwal.db-shm")));
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void losslessSqliteToPostgresForceRlsMigrationAndIdempotency() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        Path tempDir = Files.createTempDirectory("ai4j-sqlite-to-pg-live-");
        Path dbFile = tempDir.resolve("harness.db");
        Path nativeDir = tempDir.resolve("native");
        try {
            String[] alphaAndBetaWorks;
            try (SqliteHarnessDataSource sqliteDs = new SqliteHarnessDataSource(dbFile, nativeDir)) {
                alphaAndBetaWorks = populateMultiTenantSqlite(sqliteDs);
            }

            SqliteToPostgresMigrator migrator = new SqliteToPostgresMigrator();

            // 1. Dry-run migration: validates all rows and rolls back cleanly
            H2ToPostgresMigrationReport dryReport = migrator.migrate(
                    dbFile, pgJdbcUrlWithSchema, APP_ROLE, APP_PASS, true);
            Assert.assertTrue(dryReport.isDryRun());
            Assert.assertTrue(dryReport.isVerified());
            Assert.assertEquals(Arrays.asList("tenant-alpha", "tenant-beta"), dryReport.getTenantsMigrated());
            Assert.assertTrue(dryReport.getTotalSourceRows() >= 20L);
            Assert.assertEquals(dryReport.getTotalSourceRows(), dryReport.getTotalMigratedRows());

            // Confirm dry-run wrote zero committed rows
            Assert.assertEquals(0L, countPgEntitiesForTenant("tenant-alpha"));

            // 2. Real lossless migration into FORCE RLS PostgreSQL
            H2ToPostgresMigrationReport liveReport = migrator.migrate(
                    dbFile, pgJdbcUrlWithSchema, APP_ROLE, APP_PASS, false);
            Assert.assertFalse(liveReport.isDryRun());
            Assert.assertTrue(liveReport.isVerified());
            Assert.assertEquals(dryReport.getTotalSourceRows(), liveReport.getTotalMigratedRows());
            Assert.assertEquals(Arrays.asList("tenant-alpha", "tenant-beta"), liveReport.getTenantsMigrated());

            // 3. Idempotent re-run produces zero duplicates and stays verified
            H2ToPostgresMigrationReport rerunReport = migrator.migrate(
                    dbFile, pgJdbcUrlWithSchema, APP_ROLE, APP_PASS, false);
            Assert.assertTrue(rerunReport.isVerified());
            Assert.assertEquals(liveReport.getTotalSourceRows(), rerunReport.getTotalMigratedRows());

            // 4. Verify lossless entity/event/work fidelity and strict FORCE RLS cross-tenant isolation
            JdbcHarnessStore pgStore = JdbcHarnessStore.multiTenant(appPgDs, "default");
            HarnessCommandGateway pgGateway = new HarnessCommandGateway(
                    pgStore, HarnessContract.builder().build(), HarnessActor.agent("pg-verifier"));

            TenantContext.runWithTenant("tenant-alpha", () -> {
                List<TaskRecord> alphaTasks = pgGateway.listTasks();
                Assert.assertEquals(2, alphaTasks.size());
                Assert.assertNotNull(pgGateway.getWork(alphaAndBetaWorks[0]));
                Assert.assertNull("FORCE RLS must block tenant-beta work",
                        pgGateway.getWork(alphaAndBetaWorks[1]));
                Assert.assertFalse(pgGateway.eventsSince(0L, 100).isEmpty());
            });

            // 4b. Event envelope schema_version must survive migration at rest
            try (Connection conn = appPgDs.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                        ps.setString(1, "tenant-alpha");
                        ps.executeQuery();
                    }
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT COUNT(*), MIN(schema_version), MAX(schema_version) FROM ai4j_harness_events")) {
                        Assert.assertTrue(rs.next());
                        Assert.assertTrue("migrated ledger must contain events", rs.getLong(1) > 0L);
                        Assert.assertEquals("migrated events must persist schema_version=2 at rest",
                                2, rs.getInt(2));
                        Assert.assertEquals(2, rs.getInt(3));
                    }
                } finally {
                    conn.rollback();
                    conn.setAutoCommit(true);
                }
            }

            TenantContext.runWithTenant("tenant-beta", () -> {
                List<TaskRecord> betaTasks = pgGateway.listTasks();
                Assert.assertEquals(2, betaTasks.size());
                Assert.assertNotNull(pgGateway.getWork(alphaAndBetaWorks[1]));
                Assert.assertNull("FORCE RLS must block tenant-alpha work",
                        pgGateway.getWork(alphaAndBetaWorks[0]));
            });
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static String[] populateMultiTenantSqlite(SqliteHarnessDataSource sqliteDs) {
        JdbcHarnessStore sqliteStore = JdbcHarnessStore.multiTenant(sqliteDs, "default");
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                sqliteStore, HarnessContract.builder().build(), HarnessActor.agent("sqlite-seed"));
        JdbcHarnessWatermarkStore watermarkStore = new JdbcHarnessWatermarkStore(sqliteStore, true);
        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(sqliteDs, HarnessSqlDialect.SQLITE, true, true);
        JdbcPeerInboxStore peerInbox = new JdbcPeerInboxStore(sqliteStore, true);

        String alphaWorkId = seedTenant("tenant-alpha", gateway, watermarkStore, rbac, peerInbox);
        String betaWorkId = seedTenant("tenant-beta", gateway, watermarkStore, rbac, peerInbox);
        return new String[]{alphaWorkId, betaWorkId};
    }

    private static String seedTenant(String tenantId,
                                     HarnessCommandGateway gateway,
                                     JdbcHarnessWatermarkStore watermarkStore,
                                     JdbcRbacAuthorizer rbac,
                                     JdbcPeerInboxStore peerInbox) {
        return TenantContext.callWithTenant(tenantId, () -> {
            HarnessActor owner = HarnessActor.human("owner-" + tenantId);
            WorkRecord work = gateway.createWork(null, null, tenantId + " migration work", "Migrate SQLite to PG", null, owner);
            TaskRecord t1 = gateway.createTask(HarnessTaskSpec.builder()
                    .title("Base task " + tenantId).goal("Produce artifact").build(), owner);
            TaskRecord t2 = gateway.createTask(HarnessTaskSpec.builder()
                    .title("Dependent task " + tenantId).goal("Consume artifact").build(), owner);
            gateway.attachTaskToWork(work.getWorkId(), t1.getTaskId(), owner);
            gateway.attachTaskToWork(work.getWorkId(), t2.getTaskId(), owner);
            gateway.addRelation(HarnessRelationSpec.builder()
                    .type(RelationType.DEPENDS_ON)
                    .fromKind(EntityKind.TASK).fromId(t2.getTaskId())
                    .toKind(EntityKind.TASK).toId(t1.getTaskId())
                    .build(), owner);
            ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                    .taskId(t1.getTaskId()).inputSummary("Run seed slice").build(), owner);
            gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-" + tenantId).leaseDurationMillis(60_000L).build());
            gateway.recordFact(HarnessFactSpec.builder()
                    .taskId(t1.getTaskId()).statement("SQLite WAL active for " + tenantId).build(), owner);
            gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .taskId(t1.getTaskId()).executionId(exec.getExecutionId())
                    .kind("log").summary("seed log").build(), owner);
            gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .taskId(t1.getTaskId()).question("Use PG Hub?")
                    .chosenOption("Yes").rejected(Collections.singletonList("No"))
                    .build(), owner);

            watermarkStore.upsertWatermark(WatermarkRecord.builder()
                    .tenantId(tenantId).harnessId("default").pipelineName("distillation")
                    .lastEventSeq(5L).lastRunAtEpochMs(System.currentTimeMillis()).build());
            rbac.grantRole(tenantId, "owner-" + tenantId, TenantRole.TENANT_ADMIN, "eng", "system");
            peerInbox.send(PeerSendRequest.builder()
                    .senderActorId("owner-" + tenantId)
                    .recipientActorId("worker-" + tenantId)
                    .topic("migration")
                    .body("hello from sqlite " + tenantId)
                    .build());
            return work.getWorkId();
        });
    }

    private static long countPgEntitiesForTenant(String tenantId) throws SQLException {
        try (Connection conn = appPgDs.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                ps.setString(1, tenantId);
                ps.executeQuery();
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ai4j_harness_entities")) {
                long count = rs.next() ? rs.getLong(1) : 0L;
                conn.rollback();
                return count;
            }
        }
    }

    private static void prepareSchemaAndAppRole(String baseJdbcUrl,
                                                String adminUser,
                                                String adminPass) throws SQLException {
        testSchema = "ai4j_sqlite_mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN "
                    + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') THEN "
                    + "CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASS + "' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE; "
                    + "ELSE "
                    + "ALTER ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASS + "' NOSUPERUSER NOBYPASSRLS; "
                    + "END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }
        String sep = baseJdbcUrl.contains("?") ? "&" : "?";
        pgJdbcUrlWithSchema = baseJdbcUrl + sep + "currentSchema=" + testSchema;
        appPgDs = buildPgDataSource(baseJdbcUrl, APP_ROLE, APP_PASS, testSchema);
        adminDs = buildPgDataSource(baseJdbcUrl, adminUser, adminPass, testSchema);
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String pass, String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser(user);
        ds.setPassword(pass == null ? "" : pass);
        if (schema != null) {
            ds.setCurrentSchema(schema);
        }
        return ds;
    }

    private static Path resolvePgBinDir() {
        String env = trimToNull(System.getenv("AI4J_TEST_PG_BIN"));
        if (env != null) {
            Path p = Paths.get(env);
            if (Files.isDirectory(p) && Files.exists(Paths.get(executablePath(p, "initdb")))) {
                return p;
            }
        }
        return null;
    }

    private static String executablePath(Path binDir, String name) {
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        return binDir.resolve(isWin ? name + ".exe" : name).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> cmd, String label) throws Exception {
        Path tmpOut = Files.createTempFile("ai4j-sqlite-pg-cmd-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmpOut.toFile());
            Process p = pb.start();
            int code = p.waitFor();
            if (code != 0) {
                String out = new String(Files.readAllBytes(tmpOut), StandardCharsets.UTF_8);
                throw new IllegalStateException(label + " failed (exit=" + code + "): " + out);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpOut);
            } catch (Exception ignored) {
                // On Windows, a background child may still hold the handle.
            }
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static String firstNonBlank(String primary, String fallback) {
        return trimToNull(primary) != null ? primary.trim() : fallback;
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            Files.walk(dir)
                    .sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
        } catch (IOException ignored) {
            // Best effort cleanup.
        }
    }
}
