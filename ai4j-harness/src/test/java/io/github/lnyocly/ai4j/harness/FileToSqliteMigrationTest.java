package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenService;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenSpec;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Verifies lossless, idempotent migration of a rich legacy {@link FileHarnessStore}
 * into an embedded SQLite {@link JdbcHarnessStore} via {@link FileToJdbcHarnessMigrator}.
 */
public class FileToSqliteMigrationTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-file-to-sqlite-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
        }
    }

    @Test
    public void shouldMigrateRichFileHarnessStoreLosslesslyIntoEmbeddedSqlite() throws Exception {
        Path fileDir = tempDir.resolve("legacy-file-store");
        Path sqliteDb = tempDir.resolve("workspace-sqlite").resolve("harness.db");
        Path nativeDir = tempDir.resolve("native");

        HarnessActor owner = HarnessActor.owner("owner-mig");
        HarnessActor agent = HarnessActor.agent("agent-mig");

        // 1. Build a rich FileHarnessStore with works, tasks, dependencies, executions, leases,
        //    facts, decisions, evidence, delegated tokens, fleet nodes, writer epoch, and events.
        String workId;
        String t1Id;
        String t2Id;
        String readyExecId;
        long expectedWriterEpoch;
        FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(fileDir)
                .harnessId("ws-legacy")
                .build());
        try {
            HarnessCommandGateway fileGw = new HarnessCommandGateway(
                    fileStore, HarnessContract.builder().build(), agent);
            WriterEpochFence epoch = fileGw.claimWriterEpoch("legacy-node-1", 0L);
            expectedWriterEpoch = epoch.getEpoch();

            WorkRecord work = fileGw.createWork(null, null, "Legacy Migration Work", "Move to SQLite", null, owner);
            workId = work.getWorkId();
            TaskRecord t1 = fileGw.createTask(HarnessTaskSpec.builder()
                    .title("Task Alpha").goal("Completed or active work").build(), owner);
            TaskRecord t2 = fileGw.createTask(HarnessTaskSpec.builder()
                    .title("Task Beta").goal("Ready for execution").build(), owner);
            t1Id = t1.getTaskId();
            t2Id = t2.getTaskId();
            fileGw.attachTaskToWork(workId, t1Id, owner);
            fileGw.attachTaskToWork(workId, t2Id, owner);
            fileGw.addRelation(HarnessRelationSpec.builder()
                    .type(RelationType.SUPPORTS)
                    .fromKind(EntityKind.TASK).fromId(t2Id)
                    .toKind(EntityKind.TASK).toId(t1Id)
                    .build(), owner);

            ExecutionRecord exec1 = fileGw.createExecution(HarnessExecutionSpec.builder()
                    .taskId(t1Id).inputSummary("Run alpha").build(), owner);
            ExecutionRecord claimed1 = fileGw.claimExecution(exec1.getExecutionId(), "worker-alpha", 60_000L);
            fileGw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed1.getExecutionId())
                    .leaseId(claimed1.getLeaseId())
                    .fencingToken(claimed1.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("alpha done")
                    .build());

            ExecutionRecord exec2 = fileGw.createExecution(HarnessExecutionSpec.builder()
                    .taskId(t2Id).inputSummary("Pending beta execution").build(), owner);
            readyExecId = exec2.getExecutionId();

            FactRecord fact = fileGw.recordFact(HarnessFactSpec.builder()
                    .taskId(t1Id).statement("Legacy store holds facts").build(), owner);
            EvidenceRecord ev = fileGw.recordEvidence(HarnessEvidenceSpec.builder()
                    .taskId(t1Id).executionId(exec1.getExecutionId())
                    .kind("log").summary("alpha output log").build(), agent);
            fileGw.proposeDecision(HarnessDecisionSpec.builder()
                    .taskId(t1Id).question("Adopt SQLite?")
                    .chosenOption("SQLite WAL").rejected(Collections.singletonList("Flat JSON"))
                    .factIds(Collections.singletonList(fact.getFactId()))
                    .evidenceIds(Collections.singletonList(ev.getEvidenceId()))
                    .build(), owner);

            DelegatedExecutionTokenService tokenSvc = new DelegatedExecutionTokenService(fileStore);
            tokenSvc.issue(DelegatedExecutionTokenSpec.builder()
                    .tokenId("dtok-legacy-1")
                    .taskId(t2Id)
                    .runtimeSessionId("sess-legacy")
                    .allowedActions(new LinkedHashSet<String>(Arrays.asList("tool.read_file")))
                    .expiresAtEpochMs(System.currentTimeMillis() + 3_600_000L)
                    .rationale("Carry delegation into SQLite")
                    .build(), owner);

            HarnessIncrementalAccess.of(fileStore).upsertNode(FleetNodeRecord.builder()
                    .nodeId("node-legacy-1")
                    .displayName("Legacy Workstation")
                    .status(FleetNodeStatus.ACTIVE)
                    .joinedAtEpochMs(1_000L)
                    .lastHeartbeatEpochMs(2_000L)
                    .version(1L)
                    .build());
        } finally {
            fileStore.close();
        }

        // Snapshot source bytes before migration to assert strict read-only preservation
        byte[] stateBefore = Files.readAllBytes(fileDir.resolve("state.json"));
        byte[] eventsBefore = Files.readAllBytes(fileDir.resolve("events.jsonl"));

        // 2. Dry-run migration into SQLite: must verify counts and write ZERO rows
        try (SqliteHarnessDataSource sqliteDs = new SqliteHarnessDataSource(sqliteDb, nativeDir)) {
            FileToJdbcHarnessMigrator.MigrationReport dryReport = FileToJdbcHarnessMigrator.migrate(
                    fileDir, sqliteDs, HarnessSqlDialect.SQLITE, "default", "ws-legacy", true, true);
            Assert.assertTrue(dryReport.isDryRun());
            Assert.assertFalse(dryReport.isMigrated());
            Assert.assertTrue(dryReport.isVerified());
            Assert.assertEquals("SQLITE", dryReport.getDialect());
            Assert.assertEquals(2, dryReport.getSourceTasks());
            Assert.assertEquals(1, dryReport.getSourceWorks());
            Assert.assertEquals(2, dryReport.getSourceExecutions());
            Assert.assertEquals(1, dryReport.getSourceRelations());
            Assert.assertEquals(1, dryReport.getSourceNodes());
            Assert.assertEquals(expectedWriterEpoch, dryReport.getSourceWriterEpoch());

            // 3. Real lossless migration into embedded SQLite
            FileToJdbcHarnessMigrator.MigrationReport report = FileToJdbcHarnessMigrator.migrate(
                    fileDir, sqliteDs, HarnessSqlDialect.SQLITE, "default", "ws-legacy", false, true);
            Assert.assertFalse(report.isDryRun());
            Assert.assertTrue(report.isMigrated());
            Assert.assertTrue(report.isVerified());
            Assert.assertEquals("SQLITE", report.getDialect());
            Assert.assertEquals(report.getSourceEntities(), report.getInsertedEntities());
            Assert.assertEquals(report.getSourceRelations(), report.getInsertedRelations());
            Assert.assertEquals(report.getSourceLeases(), report.getInsertedLeases());
            Assert.assertEquals(report.getSourceNodes(), report.getInsertedNodes());
            Assert.assertEquals(report.getSourceEvents(), report.getInsertedEvents());
            Assert.assertEquals(1, report.getEnqueuedReadySlots());

            // 4. Idempotent second run: zero duplicates, all skipped, still verified
            FileToJdbcHarnessMigrator.MigrationReport rerun = FileToJdbcHarnessMigrator.migrate(
                    fileDir, sqliteDs, HarnessSqlDialect.SQLITE, "default", "ws-legacy", false, true);
            Assert.assertTrue(rerun.isVerified());
            Assert.assertEquals(0, rerun.getInsertedEntities());
            Assert.assertEquals(report.getSourceEntities(), rerun.getSkippedEntities());
            Assert.assertEquals(0, rerun.getInsertedEvents());
            Assert.assertEquals(report.getSourceEvents(), rerun.getSkippedEvents());

            // 5. Verify source directory was strictly read-only
            Assert.assertEquals(new String(stateBefore, StandardCharsets.UTF_8),
                    new String(Files.readAllBytes(fileDir.resolve("state.json")), StandardCharsets.UTF_8));
            Assert.assertEquals(new String(eventsBefore, StandardCharsets.UTF_8),
                    new String(Files.readAllBytes(fileDir.resolve("events.jsonl")), StandardCharsets.UTF_8));

            // 6. Open SQLite JdbcHarnessStore and verify operational parity on migrated ledger
            JdbcHarnessStore sqliteStore = JdbcHarnessStore.builder()
                    .dataSource(sqliteDs).dialect(HarnessSqlDialect.SQLITE).harnessId("ws-legacy")
                    .autoInitializeSchema(true).autoMigrateLegacyState(false).build();
            HarnessCommandGateway sqliteGw = new HarnessCommandGateway(
                    sqliteStore, HarnessContract.builder().build(), agent);

            Assert.assertEquals(expectedWriterEpoch, sqliteGw.currentWriterEpoch().getEpoch());
            Assert.assertEquals(2, sqliteGw.listTasks().size());
            Assert.assertNotNull(sqliteGw.getWork(workId));
            Assert.assertEquals(1, sqliteGw.listRelations().size());
            Assert.assertNotNull(sqliteStore.getNode("node-legacy-1"));
            Assert.assertNotNull(new DelegatedExecutionTokenService(sqliteStore).getToken("dtok-legacy-1"));

            List<HarnessEventRecord> migratedEvents = sqliteGw.eventsSince(0L, 200);
            Assert.assertEquals(report.getSourceEvents(), migratedEvents.size());

            // The READY execution carried over from FileHarnessStore should be immediately claimable!
            ExecutionRecord claimedFromSqlite = sqliteGw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("sqlite-worker-1")
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNotNull("Migrated READY execution must be claimable in SQLite", claimedFromSqlite);
            Assert.assertEquals(readyExecId, claimedFromSqlite.getExecutionId());
        }
    }
}
