package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.UUID;

/**
 * Tests for T2 Pillar 4: lossless, read-only-source, idempotent migration from
 * a standalone {@code .ai4j/harness/} {@link FileHarnessStore} into central
 * incremental {@link JdbcHarnessStore}.
 */
public class FileToJdbcHarnessMigratorTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-file-to-jdbc-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best effort cleanup.
                        }
                    });
        }
    }

    @Test
    public void dryRunAndLosslessIdempotentMigrationWithRoundTripVerification() throws Exception {
        Path workspace = tempDir.resolve("standalone-project");
        Path harnessDir = workspace.resolve(".ai4j").resolve("harness");
        FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(harnessDir)
                .harnessId("standalone-h1")
                .build());
        try {
            HarnessCommandGateway gw = new HarnessCommandGateway(fileStore);
            HarnessActor human = HarnessActor.human("founder-1");
            WorkRecord work = gw.createWork("work-m1", "scope-m", "Migration Epic",
                    "Move to central PG", HarnessBudgetPolicy.builder().maxTokens(50_000L).build(), null, human);
            TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-m1")
                    .scopeKey("scope-m")
                    .title("Migrate kernel")
                    .priority(42)
                    .requiredTags(Arrays.asList("java8", "pg"))
                    .budgetPolicy(HarnessBudgetPolicy.builder().maxCostUsd(5.0d).build())
                    .build(), human);
            TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-m2")
                    .scopeKey("scope-m")
                    .title("Verify migration")
                    .build(), human);
            gw.attachTaskToWork(work.getWorkId(), t1.getTaskId(), human);
            gw.attachTaskToWork(work.getWorkId(), t2.getTaskId(), human);
            gw.addDependency(t2.getTaskId(), t1.getTaskId(), human);

            FactRecord fact = gw.recordFact(HarnessFactSpec.builder()
                    .taskId(t1.getTaskId()).statement("Source fact intact").build(), human);
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .taskId(t1.getTaskId())
                    .question("Migrate lossless?")
                    .chosenOption("yes")
                    .factIds(Collections.singletonList(fact.getFactId()))
                    .build(), human);
            Assert.assertNotNull(dec);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .taskId(t1.getTaskId()).kind("report").summary("all green").build(), human);
            gw.claimWriterEpoch("node-local", 0L);

            // Create one completed execution and one READY execution
            ExecutionRecord doneExe = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-m1-done").taskId(t1.getTaskId()).build(), human);
            ExecutionRecord claimed = gw.claimExecution(doneExe.getExecutionId(), "worker-local", 30_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(doneExe.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done locally")
                    .build());

            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-m1-ready")
                    .taskId(t1.getTaskId())
                    .parentExecutionId("exe-m1-done")
                    .build(), human);

            // Seed a fleet node in file state
            fileStore.update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    state.getFleetNodes().put("node-local", FleetNodeRecord.builder()
                            .nodeId("node-local")
                            .status(FleetNodeStatus.ACTIVE)
                            .tags(Arrays.asList("java8", "pg"))
                            .lastHeartbeatEpochMs(HarnessSupport.now())
                            .build());
                    return state;
                }
            });
        } finally {
            fileStore.close();
        }

        // Record source state.json SHA-256 before migration to prove strictly read-only source access
        byte[] sourceStateBefore = Files.readAllBytes(harnessDir.resolve("state.json"));

        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:mig_h2_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        // 1) Dry-run from workspace root (auto-resolves .ai4j/harness)
        FileToJdbcHarnessMigrator.MigrationReport dry = FileToJdbcHarnessMigrator.migrate(
                workspace, ds, "tenant-cloud", null, true);
        Assert.assertTrue(dry.isDryRun());
        Assert.assertFalse(dry.isMigrated());
        Assert.assertTrue(dry.isVerified());
        Assert.assertEquals("standalone-h1", dry.getHarnessId());
        Assert.assertEquals(2, dry.getSourceTasks());
        Assert.assertEquals(1, dry.getSourceWorks());
        Assert.assertEquals(1, dry.getSourceDecisions());
        Assert.assertEquals(1, dry.getSourceFacts());
        Assert.assertEquals(2, dry.getSourceExecutions());
        Assert.assertEquals(1, dry.getSourceNodes());
        Assert.assertEquals(1L, dry.getSourceWriterEpoch());

        // 2) Real lossless migration
        FileToJdbcHarnessMigrator.MigrationReport live = FileToJdbcHarnessMigrator.migrate(
                workspace, ds, "tenant-cloud", null, false);
        Assert.assertFalse(live.isDryRun());
        Assert.assertTrue(live.isMigrated());
        Assert.assertTrue("round-trip mismatches: " + live.getVerificationErrors(), live.isVerified());
        Assert.assertTrue(live.getInsertedEntities() > 0);
        Assert.assertEquals(1, live.getInsertedNodes());
        Assert.assertEquals(1, live.getEnqueuedReadySlots());
        Assert.assertTrue(live.getInsertedEvents() > 0);

        // Source directory state.json must be byte-for-byte untouched
        Assert.assertArrayEquals(sourceStateBefore, Files.readAllBytes(harnessDir.resolve("state.json")));

        // Verify target JDBC store directly & claim migrated READY execution
        JdbcHarnessStore target = JdbcHarnessStore.forTenant(ds, "tenant-cloud", "standalone-h1");
        try {
            HarnessCommandGateway targetGw = new HarnessCommandGateway(target);
            TaskRecord migratedT1 = targetGw.getTask("task-m1");
            Assert.assertNotNull(migratedT1);
            Assert.assertEquals(42, migratedT1.getPriority());
            Assert.assertEquals(5.0d, migratedT1.getBudgetPolicy().getMaxCostUsd(), 1e-6);
            Assert.assertEquals(50_000L, targetGw.getWork("work-m1").getBudgetPolicy().getMaxTokens());
            Assert.assertEquals(1L, targetGw.currentWriterEpoch().getEpoch());

            ExecutionRecord claimed = targetGw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("cloud-worker-1")
                    .workerTags(Arrays.asList("java8", "pg"))
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull(claimed);
            Assert.assertEquals("exe-m1-ready", claimed.getExecutionId());
        } finally {
            target.close();
        }

        // 3) Second run must be an idempotent no-op
        FileToJdbcHarnessMigrator.MigrationReport second = FileToJdbcHarnessMigrator.migrate(
                harnessDir, ds, "tenant-cloud", "standalone-h1", false);
        Assert.assertTrue(second.isVerified());
        Assert.assertEquals(0, second.getInsertedEntities());
        Assert.assertEquals(0, second.getInsertedRelations());
        Assert.assertEquals(0, second.getInsertedLeases());
        Assert.assertEquals(0, second.getInsertedNodes());
        Assert.assertEquals(0, second.getInsertedEvents());
    }
}
