package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.runtime.CliHarnessSummarySupport;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.FileToJdbcHarnessMigrator;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies local {@code ai4j-cli} default embedded SQLite storage ({@code ~/.ai4j/workspaces/<wsId>/harness.db}),
 * automatic lossless File->SQLite migration on first open (strictly preserving read-only legacy files),
 * idempotent second open via migration marker, explicit legacy file-mode override, and idle
 * {@code checkpointAndVacuum()} health telemetry via {@code GET /harness/storage/status}.
 */
public class LocalSqliteDefaultMigrationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private String originalStoreMode;
    private String originalSqliteDir;
    private String originalSqlitePath;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        originalStoreMode = System.getProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE);
        originalSqliteDir = System.getProperty(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_DIR);
        originalSqlitePath = System.getProperty(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_PATH);
        isolatedHome = tempFolder.newFolder("ai4j-sqlite-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
        System.clearProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE);
        System.clearProperty(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_DIR);
        System.clearProperty(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_PATH);
    }

    @After
    public void tearDown() {
        restoreProp("user.home", originalUserHome);
        restoreProp(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE, originalStoreMode);
        restoreProp(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_DIR, originalSqliteDir);
        restoreProp(LocalSqliteStoreBootstrap.SYS_PROP_SQLITE_PATH, originalSqlitePath);
    }

    @Test
    public void defaultsToEmbeddedSqliteUnderHomeWorkspacesAndSupportsExplicitFileOverride() throws Exception {
        Path ws = tempFolder.newFolder("ws-default-sqlite").toPath();
        String expectedWsId = LocalSqliteStoreBootstrap.deriveWorkspaceId(ws);
        Path expectedDb = isolatedHome.resolve(".ai4j").resolve("workspaces").resolve(expectedWsId).resolve("harness.db")
                .toAbsolutePath().normalize();

        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, null, null, null)) {
            assertTrue("Default store must be JdbcHarnessStore", cp.getStore() instanceof JdbcHarnessStore);
            assertEquals(HarnessSqlDialect.SQLITE, ((JdbcHarnessStore) cp.getStore()).getDialect());
            assertEquals(expectedDb, cp.getStorageBootstrap().getDatabasePath());
            assertTrue("SQLite DB file must be created on disk", Files.isRegularFile(expectedDb));

            Map<String, Object> status = cp.storageStatus();
            assertEquals(Boolean.TRUE, status.get("ok"));
            assertEquals("sqlite", status.get("mode"));
            assertEquals("SQLITE", status.get("dialect"));
            assertEquals("wal", String.valueOf(status.get("journalMode")).toLowerCase(java.util.Locale.ROOT));
            assertEquals(Boolean.FALSE, status.get("migratedFromLegacyFile"));
        }

        // Explicit legacy file override must be respected
        Path fileWs = tempFolder.newFolder("ws-file-override").toPath();
        System.setProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE, "file");
        try (HarnessControlPlaneService cpFile = new HarnessControlPlaneService(fileWs, null, null, null)) {
            assertTrue("Explicit file mode override must use FileHarnessStore",
                    cpFile.getStore() instanceof FileHarnessStore);
            assertEquals("file", cpFile.storageStatus().get("mode"));
        }
    }

    @Test
    public void autoMigratesLegacyFileHarnessStoreLosslesslyOnceAndNeverReruns() throws Exception {
        Path ws = tempFolder.newFolder("ws-legacy-migrate").toPath();
        Path legacyDir = ws.resolve(".ai4j").resolve("harness");
        String scopeKey = ws.toAbsolutePath().normalize().toString().replace('\\', '/');
        String harnessId = LocalSqliteStoreBootstrap.deriveWorkspaceId(scopeKey);
        HarnessActor owner = HarnessActor.owner("owner-mig");
        HarnessActor agent = HarnessActor.agent("agent-mig");

        String workId;
        String taskId;
        FileHarnessStore legacyStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(legacyDir)
                .harnessId(harnessId)
                .build());
        try (HarnessCommandGateway gw = new HarnessCommandGateway(legacyStore, HarnessContract.builder().build(), agent)) {
            WorkRecord work = gw.createWork(null, scopeKey, "Legacy Wave", "Carry into SQLite", null, owner);
            workId = work.getWorkId();
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(scopeKey)
                    .title("Migrate Legacy Task")
                    .goal("Zero data loss")
                    .workId(workId)
                    .build(), owner);
            taskId = task.getTaskId();
            gw.attachTaskToWork(workId, taskId, owner);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .taskId(taskId).scopeKey(scopeKey).inputSummary("Run legacy").build(), owner);
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-legacy", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("legacy succeeded")
                    .build());
            gw.recordFact(HarnessFactSpec.builder()
                    .scopeKey(scopeKey).taskId(taskId).statement("Legacy fact preserved").build(), owner);
            gw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(scopeKey).taskId(taskId).question("Keep SQLite?").chosenOption("Yes")
                    .rejected(Collections.singletonList("Flat JSON")).build(), owner);
        } finally {
            legacyStore.close();
        }

        byte[] stateBefore = Files.readAllBytes(legacyDir.resolve("state.json"));
        byte[] eventsBefore = Files.readAllBytes(legacyDir.resolve("events.jsonl"));

        // First open: automatically migrates FileHarnessStore -> embedded SQLite and writes receipt marker
        int migratedEventCount;
        Path markerPath;
        try (HarnessControlPlaneService firstOpen = new HarnessControlPlaneService(ws, null, null, null)) {
            assertTrue(firstOpen.getStore() instanceof JdbcHarnessStore);
            assertTrue("First open must perform migration", firstOpen.getStorageBootstrap().isMigratedOnThisOpen());
            assertTrue(firstOpen.getStorageBootstrap().isMigratedFromLegacyFile());
            markerPath = firstOpen.getStorageBootstrap().getMigrationMarkerPath();
            assertNotNull(markerPath);
            assertTrue("Migration receipt marker must be written", Files.isRegularFile(markerPath));

            assertNotNull(firstOpen.getGateway().getTask(taskId));
            assertEquals("Migrate Legacy Task", firstOpen.getGateway().getTask(taskId).getTitle());
            assertNotNull(firstOpen.getGateway().getWork(workId));
            assertEquals(1, firstOpen.getGateway().listFactsInScope(scopeKey).size());
            assertEquals(1, firstOpen.getGateway().listDecisionsInScope(scopeKey).size());
            migratedEventCount = firstOpen.getGateway().eventsSince(0L, 200).size();
            assertTrue(migratedEventCount >= 5);
        }

        // Source legacy files MUST remain strictly read-only byte-for-byte
        assertEquals(new String(stateBefore, StandardCharsets.UTF_8),
                new String(Files.readAllBytes(legacyDir.resolve("state.json")), StandardCharsets.UTF_8));
        assertEquals(new String(eventsBefore, StandardCharsets.UTF_8),
                new String(Files.readAllBytes(legacyDir.resolve("events.jsonl")), StandardCharsets.UTF_8));

        long markerMtime = Files.getLastModifiedTime(markerPath).toMillis();

        // Second open: MUST be idempotent — never re-runs migration and zero duplicate records
        try (HarnessControlPlaneService secondOpen = new HarnessControlPlaneService(ws, null, null, null)) {
            assertFalse("Second open must NOT re-run migration", secondOpen.getStorageBootstrap().isMigratedOnThisOpen());
            assertTrue("Receipt still reports workspace was migrated from legacy file",
                    secondOpen.getStorageBootstrap().isMigratedFromLegacyFile());
            assertEquals(markerMtime, Files.getLastModifiedTime(markerPath).toMillis());
            assertEquals(1, secondOpen.getGateway().listTasks(scopeKey).size());
            assertEquals(migratedEventCount, secondOpen.getGateway().eventsSince(0L, 200).size());
        }

        // CliHarnessSummarySupport also reads the migrated SQLite ledger seamlessly
        CliHarnessSummarySupport summarySupport = new CliHarnessSummarySupport(ws);
        assertTrue(CliHarnessSummarySupport.hasNativeLedger(ws));
        CliHarnessSummarySupport.Snapshot snap = summarySupport.loadSnapshot(true);
        assertTrue(snap.isAvailable());
        assertEquals(1, snap.getTotalTasks());
    }

    @Test
    public void runsIdleCheckpointAndVacuumAndExposesHealthOnStorageStatusEndpoint() throws Exception {
        Path ws = tempFolder.newFolder("ws-sqlite-vacuum").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-storage-home").toPath().resolve("daemon.json");
        String token = "owner-storage-token-1";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            // Trigger workspace creation via GET /harness/storage/status
            HttpURLConnection conn = (HttpURLConnection) new URL(daemon.getUrl() + "/harness/storage/status").openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, ws.toString());
            assertEquals(200, conn.getResponseCode());
            ObjectNode statusJson = CliJson.parseObject(readAll(conn.getInputStream()));
            assertTrue(statusJson.path("ok").asBoolean());
            assertEquals("sqlite", statusJson.path("mode").asText());
            assertEquals("SQLITE", statusJson.path("dialect").asText());
            assertTrue(statusJson.path("sqlite").asBoolean());
            assertTrue(statusJson.path("exists").asBoolean());
            assertTrue(statusJson.path("databaseSizeBytes").asLong() > 0L);

            // Run periodic idle maintenance directly through HarnessAmbientDaemon
            try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, null, null, null);
                 HarnessAmbientDaemon ambient = new HarnessAmbientDaemon(
                         ws, isolatedHome.resolve(".ai4j").resolve("ambient-test.json"), cp, null, null)) {
                Map<String, Object> maint = ambient.runIdleMaintenanceNow();
                assertEquals(Boolean.TRUE, maint.get("ok"));
                assertEquals(Boolean.TRUE, maint.get("performed"));
                assertEquals(Long.valueOf(1L), maint.get("maintenanceRunCount"));
                @SuppressWarnings("unchecked")
                Map<String, Object> report = (Map<String, Object>) maint.get("report");
                assertNotNull(report);
                assertEquals("wal", String.valueOf(report.get("journalMode")).toLowerCase(java.util.Locale.ROOT));
                assertEquals(Integer.valueOf(2), report.get("autoVacuumMode"));
                assertEquals(Long.valueOf(1L), cp.storageStatus().get("maintenanceRunCount"));
            }
        } finally {
            daemon.close();
        }
    }

    @Test
    public void failsClosedWithoutWritingReceiptWhenMigrationIsUnverifiedAndPreservesRetry() throws Exception {
        // Part A: Real end-to-end FileToJdbcHarnessMigrator unverified report (duplicate seq in events.jsonl -> verified=false)
        Path wsReal = tempFolder.newFolder("ws-unverified-real").toPath();
        Path legacyDirReal = wsReal.resolve(".ai4j").resolve("harness");
        String scopeReal = wsReal.toAbsolutePath().normalize().toString().replace('\\', '/');
        String harnessIdReal = LocalSqliteStoreBootstrap.deriveWorkspaceId(scopeReal);
        HarnessActor owner = HarnessActor.owner("owner-unver");

        FileHarnessStore legacyStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(legacyDirReal).harnessId(harnessIdReal).build());
        try (HarnessCommandGateway gw = new HarnessCommandGateway(legacyStore, HarnessContract.builder().build(), owner)) {
            gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(scopeReal).title("Task Before Corrupt Event").goal("Verify fail-closed").build(), owner);
        } finally {
            legacyStore.close();
        }
        // Append a duplicate seq=1 event line so FileToJdbcHarnessMigrator round-trip verification fails (verified=false)
        Path eventsFile = legacyDirReal.resolve("events.jsonl");
        HarnessEventRecord dupEvent = HarnessEventRecord.builder()
                .seq(1L)
                .harnessId(harnessIdReal)
                .eventType("task.created")
                .entityId("dup-entity")
                .timestampEpochMs(System.currentTimeMillis())
                .build();
        Files.write(eventsFile, (HarnessJson.toJson(dupEvent) + "\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND);

        Path dbPathReal = LocalSqliteStoreBootstrap.resolveDatabasePath(scopeReal);
        Path markerReal = dbPathReal.getParent().resolve(LocalSqliteStoreBootstrap.MIGRATION_MARKER_FILE);

        try {
            LocalSqliteStoreBootstrap.openLocalStore(legacyDirReal, scopeReal, null);
            fail("Expected unverified migration to fail closed with HarnessStoreException");
        } catch (HarnessStoreException expected) {
            assertTrue("Error must explain verification failure: " + expected.getMessage(),
                    expected.getMessage().contains("round-trip verification")
                            && expected.getMessage().contains("events count mismatch"));
        }
        assertFalse("Unverified migration MUST NOT write sqlite-migration-receipt.json", Files.exists(markerReal));

        // Second attempt MUST NOT silently open a partial unverified SQLite DB; it must retry & fail closed again
        try {
            LocalSqliteStoreBootstrap.openLocalStore(legacyDirReal, scopeReal, null);
            fail("Expected retry against still-unverified source to keep failing closed");
        } catch (HarnessStoreException expected) {
            assertTrue(expected.getMessage().contains("round-trip verification"));
        }
        assertFalse("Receipt must still not exist after failed retry", Files.exists(markerReal));

        // Part B: Stub unverified migration -> fails closed with no receipt -> subsequent verified retry succeeds
        Path wsRetry = tempFolder.newFolder("ws-unverified-retry").toPath();
        Path legacyDirRetry = wsRetry.resolve(".ai4j").resolve("harness");
        String scopeRetry = wsRetry.toAbsolutePath().normalize().toString().replace('\\', '/');
        String harnessIdRetry = LocalSqliteStoreBootstrap.deriveWorkspaceId(scopeRetry);
        String taskIdRetry;
        FileHarnessStore retrySource = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(legacyDirRetry).harnessId(harnessIdRetry).build());
        try (HarnessCommandGateway gw = new HarnessCommandGateway(retrySource, HarnessContract.builder().build(), owner)) {
            taskIdRetry = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(scopeRetry).title("Retryable Legacy Task").goal("Must survive retry").build(), owner)
                    .getTaskId();
        } finally {
            retrySource.close();
        }

        Path dbPathRetry = LocalSqliteStoreBootstrap.resolveDatabasePath(scopeRetry);
        Path markerRetry = dbPathRetry.getParent().resolve(LocalSqliteStoreBootstrap.MIGRATION_MARKER_FILE);

        LocalSqliteStoreBootstrap.LegacyMigrator unverifiedMigrator = new LocalSqliteStoreBootstrap.LegacyMigrator() {
            @Override
            public FileToJdbcHarnessMigrator.MigrationReport migrate(Path dir, SqliteHarnessDataSource ds, String hid) {
                return FileToJdbcHarnessMigrator.MigrationReport.builder()
                        .sourceDirectory(dir.toString())
                        .harnessId(hid)
                        .dialect("SQLITE")
                        .migrated(true)
                        .verified(false)
                        .verificationErrors(Collections.singletonList("missing tasks entry in target JDBC store: " + taskIdRetry))
                        .build();
            }
        };

        try {
            LocalSqliteStoreBootstrap.openLocalStore(legacyDirRetry, scopeRetry, null, unverifiedMigrator);
            fail("Expected unverified MigrationReport to fail closed");
        } catch (HarnessStoreException expected) {
            assertTrue(expected.getMessage().contains("missing tasks entry"));
        }
        assertFalse("Unverified migration MUST NOT write sqlite-migration-receipt.json", Files.exists(markerRetry));

        // Retry with real default migrator now succeeds and writes verified receipt
        try (LocalSqliteStoreBootstrap.BootstrapResult recovered =
                     LocalSqliteStoreBootstrap.openLocalStore(legacyDirRetry, scopeRetry, null)) {
            assertTrue(recovered.isMigratedOnThisOpen());
            assertTrue(recovered.isMigratedFromLegacyFile());
            assertTrue("Verified retry MUST write sqlite-migration-receipt.json", Files.isRegularFile(markerRetry));
            assertEquals(Boolean.TRUE, recovered.getMigrationReceipt().get("verified"));
            assertNotNull(recovered.harnessStore().load().getTasks().get(taskIdRetry));
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static void restoreProp(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
