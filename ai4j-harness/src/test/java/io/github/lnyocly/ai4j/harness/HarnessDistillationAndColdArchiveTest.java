package io.github.lnyocly.ai4j.harness;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Comprehensive verification of {@link JdbcHarnessWatermarkStore},
 * {@link HarnessDistillationService}, {@link HarnessColdArchiveService},
 * and {@link JdbcHarnessArchiveQuerySupport}.
 */
public class HarnessDistillationAndColdArchiveTest {

    private static JdbcDataSource newH2DataSource(String prefix) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + prefix + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    @Test
    public void postgresDdlAndForceRlsContractCoversBothTables() {
        String wmPg = JdbcHarnessWatermarkStore.getWatermarkDdlSql(HarnessSqlDialect.POSTGRESQL);
        Assert.assertTrue(wmPg.contains("ai4j_harness_watermarks"));
        Assert.assertTrue(wmPg.contains("JSONB"));
        Assert.assertTrue(wmPg.contains("PRIMARY KEY (tenant_id, harness_id, pipeline_name)"));

        String archDdl = JdbcHarnessWatermarkStore.getArchiveIndexDdlSql();
        Assert.assertTrue(archDdl.contains("ai4j_harness_archive_index"));
        Assert.assertTrue(archDdl.contains("archive_state"));
        Assert.assertTrue(archDdl.contains("manifest_sha256"));
        Assert.assertTrue(archDdl.contains("bundle_sha256"));
        Assert.assertTrue(archDdl.contains("PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id)"));

        List<String> rls = JdbcHarnessWatermarkStore.getPostgresRlsDdlStatements();
        Assert.assertEquals(6, rls.size());
        String joined = String.join("\n", rls);
        Assert.assertTrue(joined.contains("ALTER TABLE ai4j_harness_watermarks ENABLE ROW LEVEL SECURITY"));
        Assert.assertTrue(joined.contains("ALTER TABLE ai4j_harness_watermarks FORCE ROW LEVEL SECURITY"));
        Assert.assertTrue(joined.contains("p_ai4j_harness_watermarks_tenant_isolation"));
        Assert.assertTrue(joined.contains("ALTER TABLE ai4j_harness_archive_index ENABLE ROW LEVEL SECURITY"));
        Assert.assertTrue(joined.contains("ALTER TABLE ai4j_harness_archive_index FORCE ROW LEVEL SECURITY"));
        Assert.assertTrue(joined.contains("p_ai4j_harness_archive_index_tenant_isolation"));
        Assert.assertTrue(joined.contains("current_setting('app.tenant_id', true)"));
    }

    @Test
    public void distillationIsStrictlyIdempotentAndAdvancesWatermarkMonotonically() {
        JdbcDataSource ds = newH2DataSource("distill_idem");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-distill")) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessActor human = HarnessActor.human("owner-1");

            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    WorkRecord work = gw.createWork("work-1", "repo/core", "Release V1.5",
                            "Ship PG archival", null, human);
                    TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-1").workId("work-1").scopeKey("repo/core")
                            .title("Build watermark store").goal("Add FORCE RLS tables").build(), human);
                    TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-2").workId("work-1").scopeKey("repo/core")
                            .title("Pending task").goal("Still running").build(), human);
                    gw.attachTaskToWork(work.getWorkId(), t1.getTaskId(), human);
                    gw.attachTaskToWork(work.getWorkId(), t2.getTaskId(), human);

                    EvidenceRecord ev = gw.recordEvidence(HarnessEvidenceSpec.builder()
                            .evidenceId("ev-1").taskId("task-1").scopeKey("repo/core")
                            .kind("test").summary("All RLS checks passed").build(), human);
                    DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                            .decisionId("dec-1").taskId("task-1").scopeKey("repo/core")
                            .question("Use two-phase archive?").chosenOption("Yes, soft-mark first")
                            .evidenceIds(Collections.singletonList(ev.getEvidenceId())).build(), human);
                    Assert.assertNotNull(dec);

                    completeTaskForTest(gw, "task-1", human);
                    gw.transitionTask("task-2", TaskStatus.ACTIVE, "still running", human);
                    markWorkStatus(store, "work-1", WorkStatus.DONE);

                    // Dry-run writes nothing and does not persist watermark.
                    DistillationResult dry = distiller.distill(DistillationOptions.builder().dryRun(true).build());
                    Assert.assertTrue(dry.isDryRun());
                    Assert.assertEquals(1, dry.getDistilledWorks());
                    Assert.assertEquals(1, dry.getDistilledTasks());
                    Assert.assertNull(wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));
                    Assert.assertEquals(0, gw.listFactsInScope("repo/core").size());

                    // Run 1: distills terminal work-1 and task-1, skips active task-2.
                    DistillationResult run1 = distiller.distill();
                    Assert.assertFalse(run1.isDryRun());
                    Assert.assertEquals(0L, run1.getPreviousWatermarkSeq());
                    Assert.assertTrue(run1.getNewWatermarkSeq() > 0L);
                    Assert.assertEquals(1, run1.getDistilledWorks());
                    Assert.assertEquals(1, run1.getDistilledTasks());
                    Assert.assertEquals(2, run1.getCreatedFactIds().size());

                    List<FactRecord> facts = gw.listFactsInScope("repo/core");
                    Assert.assertEquals(2, facts.size());
                    for (FactRecord fact : facts) {
                        Assert.assertEquals(HarnessDistillationService.SOURCE_DISTILLATION_WATERMARK, fact.getSource());
                        Assert.assertTrue(fact.isValid());
                        Assert.assertEquals("VERIFIED", fact.getConfidence());
                        Assert.assertTrue(fact.getEvidenceIds().contains("ev-1"));
                        Assert.assertNotNull(fact.getMetadata().get("sourceEntityRefs"));
                        Assert.assertNotNull(fact.getMetadata().get("idempotencyKey"));
                    }

                    // Run 2 immediately after: zero duplicate Facts, monotonic watermark.
                    DistillationResult run2 = distiller.distill();
                    Assert.assertEquals(run1.getNewWatermarkSeq(), run2.getPreviousWatermarkSeq());
                    Assert.assertEquals(run1.getNewWatermarkSeq(), run2.getNewWatermarkSeq());
                    Assert.assertEquals(0, run2.getDistilledWorks());
                    Assert.assertEquals(0, run2.getDistilledTasks());
                    Assert.assertTrue(run2.getCreatedFactIds().isEmpty());
                    Assert.assertEquals(2, gw.listFactsInScope("repo/core").size());

                    // Complete task-2 (CANCELLED) -> Run 3 picks up only task-2 and advances watermark.
                    gw.transitionTask("task-2", TaskStatus.CANCELLED, "superseded", human);
                    DistillationResult run3 = distiller.distill();
                    Assert.assertEquals(0, run3.getDistilledWorks());
                    Assert.assertEquals(1, run3.getDistilledTasks());
                    Assert.assertEquals(1, run3.getCreatedFactIds().size());
                    Assert.assertTrue(run3.getNewWatermarkSeq() > run2.getNewWatermarkSeq());
                    Assert.assertEquals(3, gw.listFactsInScope("repo/core").size());

                    // Even if watermark were reset to 0, idempotency prevents duplicate Facts!
                    wmStore.upsertWatermark(WatermarkRecord.builder()
                            .pipelineName(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION)
                            .lastEventSeq(0L)
                            .lastRunAtEpochMs(HarnessSupport.now())
                            .build());
                    DistillationResult replay = distiller.distill();
                    Assert.assertEquals(0, replay.getCreatedFactIds().size());
                    Assert.assertEquals(3, replay.getSkippedAlreadyDistilled());
                    Assert.assertEquals(3, gw.listFactsInScope("repo/core").size());
                }
            });
        }
    }

    @Test
    public void twoPhaseColdArchiveHotCursorSkipTamperProtectionAndIdempotentRestore() throws Exception {
        JdbcDataSource ds = newH2DataSource("cold_archive");
        Path blobDir = Files.createTempDirectory("ai4j-cold-archive-blobs-");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-arch");
             LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessColdArchiveService archiver = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            HarnessActor human = HarnessActor.human("owner-1");

            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-cold").scopeKey("s1").title("Cold completed task").build(), human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-hot").scopeKey("s1").title("Hot active task").build(), human);
                    gw.addDependency("task-hot", "task-cold", human);
                    ExecutionRecord exe = gw.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe-cold").taskId("task-cold").build(), human);
                    ExecutionRecord claimed = gw.claimExecution(exe.getExecutionId(), "worker-cold", 60_000L);
                    gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(claimed.getExecutionId())
                            .leaseId(claimed.getLeaseId())
                            .fencingToken(claimed.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("output ok")
                            .build());
                    completeTaskForTest(gw, "task-cold", exe.getExecutionId(), human);
                    gw.transitionTask("task-hot", TaskStatus.ACTIVE, "active", human);

                    // Before archiving, hot cursor sees both tasks.
                    Assert.assertEquals(2, gw.listTasksPage("s1", null, null, 20).size());

                    // Phase 1: default soft archive (purge=false).
                    ColdArchiveResult phase1 = archiver.archive(ColdArchiveOptions.builder()
                            .olderThanMs(Long.valueOf(0L))
                            .build());
                    Assert.assertFalse(phase1.isPurged());
                    Assert.assertNotNull(phase1.getManifestSha256());
                    Assert.assertNotNull(phase1.getBundleSha256());
                    Assert.assertEquals(2, phase1.getArchivedEntities()); // task-cold + exe-cold
                    Assert.assertTrue(phase1.getArchivedEvents() > 0);
                    Assert.assertEquals(1, phase1.getArchivedRelations());

                    // DB rows are NOT physically deleted yet in Phase 1!
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-cold"));
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-cold"));
                    Assert.assertEquals(ArchiveState.ARCHIVED,
                            wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "task-cold").getArchiveState());

                    // Hot cursor skips soft-archived task-cold automatically!
                    CursorPage<TaskRecord> hotPage = gw.listTasksPage("s1", null, null, 20);
                    Assert.assertEquals(1, hotPage.size());
                    Assert.assertEquals(1L, hotPage.getTotalCount());
                    Assert.assertEquals("task-hot", hotPage.getItems().get(0).getTaskId());

                    // Explicit includeArchived=true still sees both tasks.
                    CursorPage<TaskRecord> allPage = JdbcHarnessArchiveQuerySupport.listTasksPage(
                            store, "s1", null, null, 20, true);
                    Assert.assertEquals(2, allPage.size());
                    Assert.assertEquals(2L, allPage.getTotalCount());

                    // Negative check 1: Tampering bundle in BlobStore MUST block --purge with zero row loss!
                    Path bundlePath = blobDir.resolve("tenant-a").resolve("h-arch").resolve(phase1.getBundleSha256());
                    byte[] originalBundleBytes;
                    try {
                        originalBundleBytes = Files.readAllBytes(bundlePath);
                        byte[] tampered = new byte[originalBundleBytes.length];
                        System.arraycopy(originalBundleBytes, 0, tampered, 0, originalBundleBytes.length);
                        tampered[0] = (byte) (tampered[0] ^ 0xFF);
                        Files.write(bundlePath, tampered);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    try {
                        archiver.archive(ColdArchiveOptions.builder().purge(true).build());
                        Assert.fail("tampered bundle must reject --purge");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                expected.getErrorCode());
                    }
                    Assert.assertNotNull("tampered purge must not delete task-cold",
                            store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-cold"));
                    Assert.assertEquals(ArchiveState.ARCHIVED,
                            wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "task-cold").getArchiveState());

                    // Negative check 2: Deleting bundle from BlobStore MUST block --purge!
                    Assert.assertTrue(blobStore.delete("tenant-a", "h-arch", phase1.getBundleSha256()));
                    try {
                        archiver.purge(phase1.getManifestSha256(), human);
                        Assert.fail("missing bundle must reject purge");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                expected.getErrorCode());
                    }
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-cold"));

                    // Restore valid bundle bytes and execute Phase 2 physical purge.
                    try {
                        Files.write(bundlePath, originalBundleBytes);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    ColdArchiveResult phase2 = archiver.archive(ColdArchiveOptions.builder().purge(true).build());
                    Assert.assertTrue(phase2.isPurged());
                    Assert.assertEquals(2, phase2.getPurgedEntities());
                    Assert.assertTrue(phase2.getPurgedEvents() > 0);
                    Assert.assertEquals(1, phase2.getPurgedRelations());

                    // Now hot table rows are physically deleted & archive index is PURGED.
                    Assert.assertNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-cold"));
                    Assert.assertNull(store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-cold"));
                    ArchiveIndexRecord purgedIdx = wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "task-cold");
                    Assert.assertEquals(ArchiveState.PURGED, purgedIdx.getArchiveState());
                    Assert.assertNotNull(purgedIdx.getPurgedAtEpochMs());

                    // Restore by manifest SHA-256: entities, events, and relations return intact!
                    ArchiveRestoreResult restored = archiver.restore(phase1.getManifestSha256());
                    Assert.assertFalse(restored.isAlreadyRestored());
                    Assert.assertEquals(2, restored.getRestoredEntities());
                    Assert.assertEquals(phase1.getArchivedEvents(), restored.getRestoredEvents());
                    Assert.assertEquals(1, restored.getRestoredRelations());
                    Assert.assertTrue(restored.getUnarchivedIndexRows() >= 2);

                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-cold"));
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-cold"));
                    Assert.assertNull(wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "task-cold"));
                    Assert.assertEquals(2, gw.listTasksPage("s1", null, null, 20).size());

                    // Second restore is strictly idempotent.
                    ArchiveRestoreResult restoredAgain = archiver.restore(phase1.getManifestSha256());
                    Assert.assertTrue(restoredAgain.isAlreadyRestored());
                    Assert.assertEquals(0, restoredAgain.getRestoredEntities());
                    Assert.assertEquals(0, restoredAgain.getRestoredEvents());
                }
            });
        }
    }

    @Test
    public void rejectsActiveEntitiesAndCrossTenantRestoreAndUnboundTenant() throws Exception {
        JdbcDataSource ds = newH2DataSource("archive_neg");
        Path blobDir = Files.createTempDirectory("ai4j-archive-neg-blobs-");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-neg");
             LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessColdArchiveService archiver = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            HarnessActor human = HarnessActor.human("owner-1");

            // Unbound TenantContext fails closed.
            try {
                distiller.distill();
                Assert.fail("unbound TenantContext must fail closed");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
            }

            final String[] manifestHolder = new String[1];
            final String[] bundleHolder = new String[1];
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    gw.createWork("work-active-child", "s1", "Work with active task", "goal", null, human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-active").workId("work-active-child").scopeKey("s1")
                            .title("Active task").build(), human);
                    gw.attachTaskToWork("work-active-child", "task-active", human);
                    gw.transitionTask("task-active", TaskStatus.ACTIVE, "running", human);
                    markWorkStatus(store, "work-active-child", WorkStatus.DONE);

                    // Reject archiving active task explicitly.
                    try {
                        archiver.archive(ColdArchiveOptions.builder()
                                .entityIds(Collections.singletonList("task-active")).build());
                        Assert.fail("active task must be rejected");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                                expected.getErrorCode());
                    }

                    // Reject archiving DONE work whose child task is still ACTIVE.
                    try {
                        archiver.archive(ColdArchiveOptions.builder()
                                .entityIds(Collections.singletonList("WORK:work-active-child")).build());
                        Assert.fail("work with active child task must be rejected");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                                expected.getErrorCode());
                    }

                    // Archive a valid terminal task for tenant-a.
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-a-done").scopeKey("s1").title("Tenant A secret").build(), human);
                    completeTaskForTest(gw, "task-a-done", human);
                    ColdArchiveResult res = archiver.archive(ColdArchiveOptions.builder()
                            .entityIds(Collections.singletonList("task-a-done")).build());
                    manifestHolder[0] = res.getManifestSha256();
                    bundleHolder[0] = res.getBundleSha256();
                }
            });

            // Copy tenant-a's manifest + bundle into tenant-b's blob path to simulate forged cross-tenant restore!
            Path tenantBDir = blobDir.resolve("tenant-b").resolve("h-neg");
            Files.createDirectories(tenantBDir);
            Files.copy(blobDir.resolve("tenant-a").resolve("h-neg").resolve(manifestHolder[0]),
                    tenantBDir.resolve(manifestHolder[0]));
            Files.copy(blobDir.resolve("tenant-a").resolve("h-neg").resolve(bundleHolder[0]),
                    tenantBDir.resolve(bundleHolder[0]));

            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    try {
                        archiver.restore(manifestHolder[0]);
                        Assert.fail("cross-tenant manifest restore must be rejected");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_TENANT_MISMATCH,
                                expected.getErrorCode());
                    }
                    Assert.assertNull("tenant-b must not receive tenant-a entity",
                            store.getEntity(HarnessEntityIndex.TYPE_TASK, "task-a-done"));
                    Assert.assertEquals("tenant-b must see 0 archive index rows from tenant-a",
                            0, wmStore.listArchiveIndex(null).size());
                }
            });
        }
    }

    @Test
    public void customDistillationSummarizerProducesTraceableFact() {
        JdbcDataSource ds = newH2DataSource("distill_custom");
        try (JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "tenant-c", "h-custom")) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessActor human = HarnessActor.human("owner-c");

            gw.createTask(HarnessTaskSpec.builder().taskId("t-custom").title("Custom").build(), human);
            completeTaskForTest(gw, "t-custom", human);

            DistillationResult result = distiller.distill(DistillationOptions.builder()
                    .summarizer(new DistillationSummarizer() {
                        @Override
                        public String summarizeWork(WorkRecord work, List<TaskRecord> tasks,
                                                    List<DecisionRecord> decisions, List<EvidenceRecord> evidence) {
                            return "CUSTOM_WORK:" + work.getWorkId();
                        }

                        @Override
                        public String summarizeTask(TaskRecord task, List<DecisionRecord> decisions,
                                                    List<EvidenceRecord> evidence) {
                            return "CUSTOM_TASK:" + task.getTaskId();
                        }
                    })
                    .build());
            Assert.assertEquals(1, result.getCreatedFacts().size());
            Assert.assertEquals("CUSTOM_TASK:t-custom", result.getCreatedFacts().get(0).getStatement());
            Assert.assertEquals(HarnessDistillationService.SOURCE_DISTILLATION_WATERMARK,
                    result.getCreatedFacts().get(0).getSource());
        }
    }

    @Test
    public void distillationMultiBatchMaxItemsCompletesWithoutLivelock() {
        JdbcDataSource ds = newH2DataSource("distill_b1_batches");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-b1")) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessActor human = HarnessActor.human("owner-b1");

            TenantContext.runWithTenant("tenant-b1", new Runnable() {
                @Override
                public void run() {
                    for (int i = 1; i <= 5; i++) {
                        String id = "task-b1-" + i;
                        gw.createTask(HarnessTaskSpec.builder()
                                .taskId(id).scopeKey("repo/b1").title("Batch task " + i).build(), human);
                        completeTaskForTest(gw, id, human);
                    }

                    // Batch 1 (maxItems=2): distills first 2, withholds watermark because 3 remain.
                    DistillationResult r1 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(2, r1.getDistilledTasks());
                    Assert.assertEquals(0, r1.getSkippedAlreadyDistilled());
                    Assert.assertEquals(0L, r1.getNewWatermarkSeq());

                    // Batch 2 (maxItems=2): skips first 2, distills next 2 (must NOT livelock!).
                    DistillationResult r2 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(2, r2.getDistilledTasks());
                    Assert.assertEquals(2, r2.getSkippedAlreadyDistilled());
                    Assert.assertEquals(0L, r2.getNewWatermarkSeq());

                    // Batch 3 (maxItems=2): skips first 4, distills final 1 and advances watermark!
                    DistillationResult r3 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(1, r3.getDistilledTasks());
                    Assert.assertEquals(4, r3.getSkippedAlreadyDistilled());
                    Assert.assertTrue("watermark must advance after final batch", r3.getNewWatermarkSeq() > 0L);

                    // Batch 4: steady state, zero work, watermark unchanged.
                    DistillationResult r4 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(0, r4.getDistilledTasks());
                    Assert.assertEquals(0, r4.getSkippedAlreadyDistilled());
                    Assert.assertEquals(r3.getNewWatermarkSeq(), r4.getNewWatermarkSeq());
                    Assert.assertEquals(5, gw.listFactsInScope("repo/b1").size());

                    // Post-watermark multi-batch (prevWatermarkSeq > 0): add 3 more terminal tasks with maxItems=2.
                    for (int i = 6; i <= 8; i++) {
                        String id = "task-b1-" + i;
                        gw.createTask(HarnessTaskSpec.builder()
                                .taskId(id).scopeKey("repo/b1").title("Post-wm task " + i).build(), human);
                        completeTaskForTest(gw, id, human);
                    }
                    DistillationResult p1 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(2, p1.getDistilledTasks());
                    Assert.assertEquals(r4.getNewWatermarkSeq(), p1.getNewWatermarkSeq());

                    DistillationResult p2 = distiller.distill(DistillationOptions.builder().maxItems(2).build());
                    Assert.assertEquals(1, p2.getDistilledTasks());
                    Assert.assertEquals(2, p2.getSkippedAlreadyDistilled());
                    Assert.assertTrue(p2.getNewWatermarkSeq() > r4.getNewWatermarkSeq());
                    Assert.assertEquals(8, gw.listFactsInScope("repo/b1").size());
                }
            });
        }
    }

    @Test
    public void filteredDistillationDoesNotAdvanceSharedDefaultWatermark() {
        JdbcDataSource ds = newH2DataSource("distill_b3_filter");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-b3")) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessActor human = HarnessActor.human("owner-b3");

            TenantContext.runWithTenant("tenant-b3", new Runnable() {
                @Override
                public void run() {
                    gw.createWork("work-a", "scope-a", "Work A", "goal", null, human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-a").workId("work-a").scopeKey("scope-a").title("Task A").build(), human);
                    completeTaskForTest(gw, "task-a", human);
                    markWorkStatus(store, "work-a", WorkStatus.DONE);

                    gw.createWork("work-b", "scope-b", "Work B", "goal", null, human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-b").workId("work-b").scopeKey("scope-b").title("Task B").build(), human);
                    completeTaskForTest(gw, "task-b", human);
                    markWorkStatus(store, "work-b", WorkStatus.DONE);

                    // 1. Scoped run on scope-a must NOT touch the shared default "distillation" watermark.
                    DistillationResult scopedA = distiller.distill(DistillationOptions.builder()
                            .scopeKey("scope-a").build());
                    Assert.assertEquals(1, scopedA.getDistilledWorks());
                    Assert.assertEquals(1, scopedA.getDistilledTasks());
                    Assert.assertNotEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION, scopedA.getPipelineName());
                    Assert.assertNull("scoped run must not advance shared default watermark",
                            wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));

                    // Repeat scope-a is incremental and idempotent on its isolated watermark.
                    DistillationResult scopedA2 = distiller.distill(DistillationOptions.builder()
                            .scopeKey("scope-a").build());
                    Assert.assertEquals(0, scopedA2.getCreatedFactIds().size());
                    Assert.assertEquals(scopedA.getNewWatermarkSeq(), scopedA2.getNewWatermarkSeq());

                    // 2. Scoped run on scope-b still sees scope-b entities (not dropped!).
                    DistillationResult scopedB = distiller.distill(DistillationOptions.builder()
                            .scopeKey("scope-b").build());
                    Assert.assertEquals(1, scopedB.getDistilledWorks());
                    Assert.assertEquals(1, scopedB.getDistilledTasks());
                    Assert.assertNull(wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));

                    // 3. Entity-type filtered run (includeWorks=false) must NOT drop undistilled works.
                    gw.createWork("work-c", "scope-c", "Work C", "goal", null, human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-c").workId("work-c").scopeKey("scope-c").title("Task C").build(), human);
                    completeTaskForTest(gw, "task-c", human);
                    markWorkStatus(store, "work-c", WorkStatus.DONE);

                    DistillationResult tasksOnly = distiller.distill(DistillationOptions.builder()
                            .includeWorks(false).includeTasks(true).build());
                    Assert.assertEquals(0, tasksOnly.getDistilledWorks());
                    Assert.assertEquals(1, tasksOnly.getDistilledTasks());
                    Assert.assertNotEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION, tasksOnly.getPipelineName());
                    Assert.assertNull(wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));

                    // 4. Subsequent unfiltered default run distills remaining work-c with zero duplicates.
                    DistillationResult unscoped = distiller.distill();
                    Assert.assertEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION, unscoped.getPipelineName());
                    Assert.assertEquals(1, unscoped.getDistilledWorks());
                    Assert.assertEquals(0, unscoped.getDistilledTasks());
                    Assert.assertEquals(5, unscoped.getSkippedAlreadyDistilled());
                    Assert.assertNotNull(wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));
                    Assert.assertEquals(2, gw.listFactsInScope("scope-a").size());
                    Assert.assertEquals(2, gw.listFactsInScope("scope-b").size());
                    Assert.assertEquals(2, gw.listFactsInScope("scope-c").size());
                }
            });
        }
    }

    @Test
    public void filteredPurgeRespectsScopeCutoffAndRejectsSharedManifestPartialPurge() throws Exception {
        JdbcDataSource ds = newH2DataSource("archive_b2_filters");
        Path blobDir = Files.createTempDirectory("ai4j-b2-archive-blobs-");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-b2");
             LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gw = newTestGateway(store);
            HarnessColdArchiveService archiver = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            HarnessActor human = HarnessActor.human("owner-b2");

            TenantContext.runWithTenant("tenant-b2", new Runnable() {
                @Override
                public void run() {
                    // --- Part 1: Scope isolation during purge ---
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-s1").scopeKey("s1").title("Scope 1").build(), human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-s2").scopeKey("s2").title("Scope 2").build(), human);
                    completeTaskForTest(gw, "t-s1", human);
                    completeTaskForTest(gw, "t-s2", human);

                    ColdArchiveResult softS1 = archiver.archive(ColdArchiveOptions.builder()
                            .scopeKey("s1").olderThanMs(Long.valueOf(0L)).build());
                    ColdArchiveResult softS2 = archiver.archive(ColdArchiveOptions.builder()
                            .scopeKey("s2").olderThanMs(Long.valueOf(0L)).build());
                    Assert.assertNotNull(softS1.getManifestSha256());
                    Assert.assertNotNull(softS2.getManifestSha256());

                    ColdArchiveResult purgeS1 = archiver.archive(ColdArchiveOptions.builder()
                            .scopeKey("s1").olderThanMs(Long.valueOf(0L)).purge(true).build());
                    Assert.assertTrue(purgeS1.isPurged());
                    Assert.assertEquals(Collections.singletonList(softS1.getManifestSha256()),
                            purgeS1.getPurgedManifestSha256s());
                    Assert.assertNull("t-s1 must be purged", store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-s1"));
                    Assert.assertNotNull("t-s2 outside scope must NOT be purged",
                            store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-s2"));
                    Assert.assertEquals(ArchiveState.ARCHIVED,
                            wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "t-s2").getArchiveState());

                    // --- Part 2: Cutoff isolation during purge ---
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-old").scopeKey("s-time").title("Old").build(), human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-new").scopeKey("s-time").title("New").build(), human);
                    completeTaskForTest(gw, "t-old", human);
                    completeTaskForTest(gw, "t-new", human);

                    long now = HarnessSupport.now();
                    long tenDaysAgo = now - 10L * 86_400_000L;
                    long fiveDaysAgo = now - 5L * 86_400_000L;
                    setEntityUpdatedAt(ds, "tenant-b2", "h-b2", HarnessEntityIndex.TYPE_TASK, "t-old", tenDaysAgo);
                    setEntityUpdatedAt(ds, "tenant-b2", "h-b2", HarnessEntityIndex.TYPE_EXECUTION, "exe_t-old", tenDaysAgo);

                    ColdArchiveResult softOld = archiver.archive(ColdArchiveOptions.builder()
                            .entityIds(Collections.singletonList("t-old")).build());
                    ColdArchiveResult softNew = archiver.archive(ColdArchiveOptions.builder()
                            .entityIds(Collections.singletonList("t-new")).build());
                    Assert.assertNotNull(softOld.getManifestSha256());
                    Assert.assertNotNull(softNew.getManifestSha256());

                    ColdArchiveResult purgeOldOnly = archiver.archive(ColdArchiveOptions.builder()
                            .scopeKey("s-time")
                            .archivedBeforeEpochMs(Long.valueOf(fiveDaysAgo))
                            .purge(true)
                            .build());
                    Assert.assertTrue(purgeOldOnly.isPurged());
                    Assert.assertEquals(Collections.singletonList(softOld.getManifestSha256()),
                            purgeOldOnly.getPurgedManifestSha256s());
                    Assert.assertNull("t-old before cutoff must be purged",
                            store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-old"));
                    Assert.assertNotNull("t-new after cutoff must NOT be purged",
                            store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-new"));
                    Assert.assertEquals(ArchiveState.ARCHIVED,
                            wmStore.getArchiveIndex(HarnessEntityIndex.TYPE_TASK, "t-new").getArchiveState());

                    // --- Part 3 & 4: Mixed-scope batch manifest & single entityId shared manifest ---
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-mix-a").scopeKey("mix-a").title("Mix A").build(), human);
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("t-mix-b").scopeKey("mix-b").title("Mix B").build(), human);
                    completeTaskForTest(gw, "t-mix-a", human);
                    completeTaskForTest(gw, "t-mix-b", human);

                    ColdArchiveResult softMix = archiver.archive(ColdArchiveOptions.builder()
                            .entityIds(Arrays.asList("t-mix-a", "t-mix-b")).build());
                    Assert.assertNotNull(softMix.getManifestSha256());

                    // Scoped purge on mix-a must NOT purge the mixed manifest containing mix-b.
                    ColdArchiveResult scopedMixPurge = archiver.archive(ColdArchiveOptions.builder()
                            .scopeKey("mix-a").olderThanMs(Long.valueOf(0L)).purge(true).build());
                    Assert.assertFalse(scopedMixPurge.isPurged());
                    Assert.assertEquals(0, scopedMixPurge.getPurgedEntities());
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-a"));
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-b"));

                    // Explicit single entityId purge on shared batch manifest MUST fail closed!
                    try {
                        archiver.archive(ColdArchiveOptions.builder()
                                .entityIds(Collections.singletonList("t-mix-a"))
                                .purge(true)
                                .build());
                        Assert.fail("single entityId purge on shared batch manifest must be rejected");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_PARTIAL_MANIFEST_PURGE_DENIED,
                                expected.getErrorCode());
                    }
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-a"));
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-b"));

                    // Including all entities in the batch manifest succeeds.
                    ColdArchiveResult fullBatchPurge = archiver.archive(ColdArchiveOptions.builder()
                            .entityIds(Arrays.asList("t-mix-a", "t-mix-b"))
                            .purge(true)
                            .build());
                    Assert.assertTrue(fullBatchPurge.isPurged());
                    Assert.assertNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-a"));
                    Assert.assertNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "t-mix-b"));
                }
            });
        }
    }

    private static void setEntityUpdatedAt(JdbcDataSource ds,
                                           String tenantId,
                                           String harnessId,
                                           String entityType,
                                           String entityId,
                                           long updatedAtEpochMs) {
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE ai4j_harness_entities SET updated_at = ? "
                             + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?")) {
            ps.setLong(1, updatedAtEpochMs);
            ps.setString(2, tenantId);
            ps.setString(3, harnessId);
            ps.setString(4, entityType);
            ps.setString(5, entityId);
            Assert.assertEquals(1, ps.executeUpdate());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static HarnessCommandGateway newTestGateway(JdbcHarnessStore store) {
        return new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("test-agent"));
    }

    private static void completeTaskForTest(HarnessCommandGateway gw, String taskId, HarnessActor owner) {
        ExecutionRecord exe = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exe_" + taskId).taskId(taskId).build(), owner);
        ExecutionRecord claimed = gw.claimExecution(exe.getExecutionId(), "worker-1", 60_000L);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        completeTaskForTest(gw, taskId, exe.getExecutionId(), owner);
    }

    private static void completeTaskForTest(HarnessCommandGateway gw,
                                            String taskId,
                                            String executionId,
                                            HarnessActor owner) {
        TaskRecord current = gw.getTask(taskId);
        if (current != null && current.getStatus() == TaskStatus.PLANNED) {
            gw.transitionTask(taskId, TaskStatus.ACTIVE, "start", owner);
        }
        SubmissionRecord sub = gw.submitTask(taskId, executionId,
                HarnessSubmissionSpec.builder().completionClaim("completed").build(),
                HarnessActor.agent("worker-1"));
        gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                HarnessActor.human("reviewer-1"));
        gw.completeTask(taskId, sub.getSubmissionId(), owner);
    }

    private static void markWorkStatus(JdbcHarnessStore store, final String workId, final WorkStatus status) {
        store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, workId);
                WorkRecord work = row.decode(WorkRecord.class);
                work.setStatus(status);
                work.setVersion(Math.max(1L, work.getVersion()) + 1L);
                work.setUpdatedAtEpochMs(HarnessSupport.now());
                HarnessEntityRecord updated = HarnessEntityIndex.fromWork(
                        ctx.getTenantId(), ctx.getHarnessId(), work);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                ctx.appendEvent("work.status_updated", HarnessEntityIndex.TYPE_WORK, workId,
                        updated.getEntityVersion(), "human:owner-1",
                        HarnessSupport.mapOf("status", status.name()),
                        updated.getPayloadJson(), null);
                return null;
            }
        });
    }
}
