package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenRecord;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenService;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenSpec;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Multi-store contract parity & Guardrail #1 verification suite asserting identical
 * semantics across {@link FileHarnessStore}, embedded SQLite {@link JdbcHarnessStore},
 * and H2 {@link JdbcHarnessStore}, plus zero hot-path {@code store.load()} reads and
 * lock-free concurrent SQLite gateway traffic.
 */
public class MultiStoreContractParityTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-multi-store-parity-");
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
    public void fileStoreShouldSatisfyFullContractParity() {
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("file-parity"))
                .harnessId("parity-file")
                .build());
        try {
            runFullContractSuite("file", store);
        } finally {
            store.close();
        }
    }

    @Test
    public void sqliteStoreShouldSatisfyFullContractParity() {
        Path dbFile = tempDir.resolve("sqlite-parity").resolve("harness.db");
        Path nativeDir = tempDir.resolve("native");
        try (SqliteHarnessDataSource ds = new SqliteHarnessDataSource(dbFile, nativeDir)) {
            JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(ds).dialect(HarnessSqlDialect.SQLITE).harnessId("parity-sqlite")
                    .autoInitializeSchema(true).autoMigrateLegacyState(false).build();
            runFullContractSuite("sqlite", store);
        }
    }

    @Test
    public void h2StoreShouldSatisfyFullContractParity() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:parity_h2_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .dialect(HarnessSqlDialect.H2)
                .harnessId("parity-h2")
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build();
        try {
            runFullContractSuite("h2", store);
        } finally {
            store.close();
        }
    }

    @Test
    public void hotReadPathsShouldNeverInvokeFullStateLoadOnSqliteAndH2() {
        Path dbFile = tempDir.resolve("hot-read-sqlite").resolve("harness.db");
        Path nativeDir = tempDir.resolve("native-hot");
        try (SqliteHarnessDataSource sqliteDs = new SqliteHarnessDataSource(dbFile, nativeDir)) {
            JdbcHarnessStore sqliteStore = JdbcHarnessStore.builder()
                    .dataSource(sqliteDs).dialect(HarnessSqlDialect.SQLITE).harnessId("hot-sqlite")
                    .autoInitializeSchema(true).autoMigrateLegacyState(false).build();
            verifyZeroFullStateLoadOnHotPaths(sqliteStore);
        }

        JdbcDataSource h2Ds = new JdbcDataSource();
        h2Ds.setURL("jdbc:h2:mem:hot_read_h2_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        h2Ds.setUser("sa");
        h2Ds.setPassword("");
        JdbcHarnessStore h2Store = JdbcHarnessStore.builder()
                .dataSource(h2Ds)
                .dialect(HarnessSqlDialect.H2)
                .harnessId("hot-h2")
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build();
        try {
            verifyZeroFullStateLoadOnHotPaths(h2Store);
        } finally {
            h2Store.close();
        }
    }

    @Test
    public void concurrentSqliteGatewayWritesAndReadsShouldNeverThrowSqliteBusy() throws Exception {
        Path dbFile = tempDir.resolve("concurrent-sqlite").resolve("harness.db");
        Path nativeDir = tempDir.resolve("native-concurrent");
        try (SqliteHarnessDataSource ds = new SqliteHarnessDataSource(dbFile, nativeDir)) {
            JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(ds).dialect(HarnessSqlDialect.SQLITE).harnessId("concurrent-sqlite")
                    .autoInitializeSchema(true).autoMigrateLegacyState(false).build();
            final HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), HarnessActor.agent("coordinator"));
            final HarnessActor owner = HarnessActor.owner("owner-1");

            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<?>> futures = new ArrayList<Future<?>>();
                // 4 writer threads creating tasks + executions + claiming + heartbeating
                for (int w = 0; w < 4; w++) {
                    final int workerIdx = w;
                    futures.add(pool.submit((Callable<Void>) () -> {
                        for (int i = 0; i < 8; i++) {
                            TaskRecord t = gateway.createTask(HarnessTaskSpec.builder()
                                    .title("W" + workerIdx + "-T" + i)
                                    .goal("Concurrent SQLite write " + i)
                                    .idempotencyKey("conc-" + workerIdx + "-" + i)
                                    .build(), owner);
                            ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                                    .taskId(t.getTaskId())
                                    .inputSummary("slice-" + i)
                                    .build(), owner);
                            ExecutionRecord claimed = gateway.claimExecution(
                                    exec.getExecutionId(), "worker-" + workerIdx, 30_000L);
                            gateway.heartbeatLease(claimed.getExecutionId(), claimed.getLeaseId(),
                                    claimed.getFencingToken(), "worker-" + workerIdx, 30_000L);
                        }
                        return null;
                    }));
                }
                // 4 reader threads projecting agenda, listing tasks, and tailing events concurrently
                for (int r = 0; r < 4; r++) {
                    futures.add(pool.submit((Callable<Void>) () -> {
                        for (int i = 0; i < 15; i++) {
                            gateway.listTasks();
                            gateway.getAgendaQueryService().projectAgenda("owner-1", null);
                            gateway.eventsSince(0L, 50);
                        }
                        return null;
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }

            Assert.assertEquals(32, gateway.listTasks().size());
            Assert.assertEquals(32, gateway.listExecutions().size());
            Assert.assertFalse(gateway.eventsSince(0L, 100).isEmpty());
        }
    }

    @Test
    public void nonIncrementalAdapterShouldEvictOnCloseAndReclaimOnGc() {
        // 1. FileHarnessStore.close() immediately evicts adapter cache entry
        FileHarnessStore fileStore1 = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("evict-file-close"))
                .harnessId("evict-1")
                .build());
        HarnessIncrementalStore inc1 = HarnessIncrementalAccess.of(fileStore1);
        Assert.assertNotNull(inc1);
        Assert.assertTrue(HarnessIncrementalAccess.isCached(fileStore1));
        fileStore1.close();
        Assert.assertFalse("FileHarnessStore.close() must evict adapter entry",
                HarnessIncrementalAccess.isCached(fileStore1));

        // 2. HarnessCommandGateway.close() immediately evicts adapter cache entry
        FileHarnessStore fileStore2 = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("evict-gateway-close"))
                .harnessId("evict-2")
                .build());
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                fileStore2, HarnessContract.builder().build(), HarnessActor.human("owner-close"));
        gateway.listTasks();
        Assert.assertTrue(HarnessIncrementalAccess.isCached(fileStore2));
        gateway.close();
        Assert.assertFalse("HarnessCommandGateway.close() must evict adapter entry",
                HarnessIncrementalAccess.isCached(fileStore2));

        // 2b. StateBackedIncrementalStore.close() immediately evicts adapter cache entry
        FileHarnessStore fileStore3 = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("evict-adapter-close"))
                .harnessId("evict-3")
                .build());
        HarnessIncrementalStore inc3 = HarnessIncrementalAccess.of(fileStore3);
        Assert.assertTrue(HarnessIncrementalAccess.isCached(fileStore3));
        inc3.close();
        Assert.assertFalse("StateBackedIncrementalStore.close() must evict adapter entry",
                HarnessIncrementalAccess.isCached(fileStore3));

        // 3. Unclosed custom non-incremental HarnessStore must still be GC-reclaimable (no value->key cycle)
        HarnessStore unclosed = new SimpleMemoryHarnessStore("gc-test");
        HarnessBlobRecord blob = HarnessBlobRecord.builder()
                .blobId("blob-gc-1").entityType("TASK").entityId("task-gc-1")
                .sha256("sha-gc-1").contentType("text/plain").sizeBytes(4L).build();
        HarnessIncrementalAccess.of(unclosed).putBlob(blob);
        Assert.assertNotNull("AdapterState must persist across repeated of() calls while store is reachable",
                HarnessIncrementalAccess.of(unclosed).getBlob("blob-gc-1"));
        Assert.assertTrue(HarnessIncrementalAccess.isCached(unclosed));

        WeakReference<HarnessStore> weakRef = new WeakReference<HarnessStore>(unclosed);
        unclosed = null;
        for (int attempt = 0; attempt < 30 && weakRef.get() != null; attempt++) {
            System.gc();
            HarnessIncrementalAccess.cachedAdapterCount();
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Assert.assertNull("Unclosed non-incremental HarnessStore must be reclaimed by GC without leaking in ADAPTERS",
                weakRef.get());
    }

    @Test
    public void stateWriteContextShouldSeeStagedBlobsAndAvoidPrematureBootstrapOnRollback() {
        final boolean[] failNextUpdate = new boolean[]{false};
        HarnessStore store = new SimpleMemoryHarnessStore("staging-test") {
            @Override
            public HarnessState update(HarnessStateMutation mutation) {
                if (failNextUpdate[0]) {
                    throw new HarnessStoreException("simulated persistence failure");
                }
                return super.update(mutation);
            }
        };
        try {
            HarnessIncrementalStore inc = HarnessIncrementalAccess.of(store);
            // 1. Staged blobs are visible via getBlob, findBlobBySha256, and listBlobsByEntity within same tx
            inc.inWriteTransaction(ctx -> {
                HarnessBlobRecord staged = HarnessBlobRecord.builder()
                        .blobId("blob-staged-1").entityType("TASK").entityId("t-1")
                        .sha256("deadbeef01").contentType("text/plain").sizeBytes(12L).build();
                ctx.putBlob(staged);
                Assert.assertNotNull(ctx.getBlob("blob-staged-1"));
                Assert.assertNotNull("findBlobBySha256 must see staged blob in same write tx",
                        ctx.findBlobBySha256("deadbeef01"));
                Assert.assertEquals("listBlobsByEntity must see staged blob in same write tx",
                        1, ctx.listBlobsByEntity("TASK", "t-1").size());
                return null;
            });

            // 2. Aborted tx does not commit staged blobs
            try {
                inc.inWriteTransaction(ctx -> {
                    ctx.putBlob(HarnessBlobRecord.builder()
                            .blobId("blob-aborted").entityType("TASK").entityId("t-1")
                            .sha256("deadbeef02").contentType("text/plain").sizeBytes(5L).build());
                    throw new IllegalStateException("abort");
                });
                Assert.fail("Expected abort exception");
            } catch (IllegalStateException expected) {
                // expected
            }
            Assert.assertNull(inc.getBlob("blob-aborted"));

            // 3. Seed a READY execution directly in state (simulating pre-existing unbootstrapped READY execution),
            //    fail the first claimNextReadyLease persistence write, then verify next claim succeeds!
            store.update(state -> {
                state.getExecutions().put("exe-boot-1", ExecutionRecord.builder()
                        .executionId("exe-boot-1").taskId("task-boot-1")
                        .status(ExecutionStatus.READY).priority(5)
                        .createdAtEpochMs(1000L).updatedAtEpochMs(1000L).build());
                return state;
            });
            failNextUpdate[0] = true;
            try {
                inc.claimNextReadyLease(LeaseClaimRequest.builder().workerId("w-1").build());
                Assert.fail("Expected simulated persistence failure");
            } catch (HarnessStoreException expected) {
                // expected
            }
            failNextUpdate[0] = false;
            ClaimedLeaseSlot claimed = inc.claimNextReadyLease(LeaseClaimRequest.builder().workerId("w-2").build());
            Assert.assertNotNull("Rolled-back claimNextReadyLease must not lose READY execution bootstrap", claimed);
            Assert.assertEquals("exe-boot-1", claimed.getExecutionId());
        } finally {
            HarnessIncrementalAccess.evict(store);
        }
    }

    private void runFullContractSuite(String label, HarnessStore store) {
        HarnessActor owner = HarnessActor.owner("owner-alice");
        HarnessActor reviewer = HarnessActor.agent("reviewer-bob");
        HarnessActor workerAgent = HarnessActor.agent("coder-carol");

        HarnessContract contract = HarnessContract.builder()
                .requiresContentPinnedConsent(true)
                .requiresApprovedReview(true)
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, workerAgent);

        // 1. Task & Work lifecycle + Idempotency replay
        WorkRecord work = gateway.createWork(null, null, "Parity Work " + label, "Verify full parity", null, owner);
        TaskRecord t1 = gateway.createTask(HarnessTaskSpec.builder()
                .title("Task 1 " + label)
                .goal("Build foundation")
                .idempotencyKey("idem-task-1")
                .build(), owner);
        TaskRecord t1Replay = gateway.createTask(HarnessTaskSpec.builder()
                .title("Task 1 duplicate")
                .goal("Should replay")
                .idempotencyKey("idem-task-1")
                .build(), owner);
        Assert.assertEquals(label + ": task idempotency replay", t1.getTaskId(), t1Replay.getTaskId());

        TaskRecord t2 = gateway.createTask(HarnessTaskSpec.builder()
                .title("Task 2 " + label)
                .goal("Depends on Task 1")
                .build(), owner);
        gateway.attachTaskToWork(work.getWorkId(), t1.getTaskId(), owner);
        gateway.attachTaskToWork(work.getWorkId(), t2.getTaskId(), owner);
        gateway.addDependency(t2.getTaskId(), t1.getTaskId(), owner);
        gateway.updateTask(t1.getTaskId(), "Task 1 Updated", "Build solid foundation", "step 1", null, owner);
        Assert.assertEquals("Task 1 Updated", gateway.getTask(t1.getTaskId()).getTitle());
        Assert.assertEquals(1, gateway.listRunnableTasks().size());
        Assert.assertEquals(t1.getTaskId(), gateway.listRunnableTasks().get(0).getTaskId());

        // 2. Execution creation (with idempotency), lease claim, heartbeat, reclaim & fencing
        ExecutionRecord e1 = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(t1.getTaskId())
                .inputSummary("Execute task 1")
                .idempotencyKey("idem-exe-1")
                .build(), owner);
        ExecutionRecord e1Replay = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(t1.getTaskId())
                .inputSummary("Replay task 1")
                .idempotencyKey("idem-exe-1")
                .build(), owner);
        Assert.assertEquals(label + ": execution idempotency replay", e1.getExecutionId(), e1Replay.getExecutionId());

        ExecutionRecord claimed1 = gateway.claimNextExecution(LeaseClaimRequest.builder()
                .workerId("worker-1")
                .leaseDurationMillis(5_000L)
                .build());
        Assert.assertNotNull(label + ": claimed1", claimed1);
        Assert.assertEquals(e1.getExecutionId(), claimed1.getExecutionId());
        Assert.assertEquals(1L, claimed1.getFencingToken());

        LeaseHeartbeatResult hb = gateway.heartbeatLease(
                claimed1.getExecutionId(), claimed1.getLeaseId(), claimed1.getFencingToken(), "worker-1", 5_000L);
        Assert.assertEquals(1L, hb.getFencingToken());

        // Reclaim expired lease and assert monotonic fencing token increment + stale fence rejection
        LeaseReclaimResult reclaimed = gateway.reclaimExpiredLeases(
                hb.getExpiresAtEpochMs() + 1_000L, true, 10, owner);
        Assert.assertEquals(1, reclaimed.getReclaimedExecutionIds().size());

        try {
            gateway.heartbeatLease(claimed1.getExecutionId(), claimed1.getLeaseId(),
                    claimed1.getFencingToken(), "worker-1", 5_000L);
            Assert.fail(label + ": stale fencing token must be rejected");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
        }

        ExecutionRecord claimed2 = gateway.claimNextExecution(LeaseClaimRequest.builder()
                .workerId("worker-2")
                .leaseDurationMillis(60_000L)
                .build());
        Assert.assertNotNull(label + ": claimed2", claimed2);
        Assert.assertTrue(label + ": fencing token must increase monotonically",
                claimed2.getFencingToken() > claimed1.getFencingToken());

        // Persist SUCCEEDED outcome so submission can be completed
        ExecutionRecord finished = gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed2.getExecutionId())
                .leaseId(claimed2.getLeaseId())
                .fencingToken(claimed2.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("all checks green")
                .build());
        Assert.assertEquals(ExecutionStatus.SUCCEEDED, finished.getStatus());

        // 3. Governance separation: Submission -> Agent ExecutionReview -> Human ContentPinnedConsent
        EvidenceRecord ev = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(t1.getTaskId())
                .executionId(finished.getExecutionId())
                .kind("test_report")
                .summary("unit suite green")
                .build(), workerAgent);
        SubmissionRecord sub = gateway.submitTask(t1.getTaskId(), finished.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Task 1 implemented")
                        .evidenceIds(Collections.singletonList(ev.getEvidenceId()))
                        .build(), workerAgent);
        Assert.assertEquals(TaskStatus.IN_REVIEW, gateway.getTask(t1.getTaskId()).getStatus());

        gateway.recordAcceptance(AcceptanceRecord.builder()
                .acceptanceId("acc-" + label + "-1")
                .taskId(t1.getTaskId())
                .executionId(finished.getExecutionId())
                .submissionId(sub.getSubmissionId())
                .checkId("unit-tests")
                .status(HarnessAcceptanceStatus.PASS)
                .summary("All parity checks passed")
                .build(), owner);

        ExecutionReviewRecord execRev = gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub.getSubmissionId())
                .submissionDigest(sub.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .findingsSummary("Clean diff")
                .rationale("All invariants verified")
                .build(), reviewer);
        Assert.assertEquals(ReviewVerdict.APPROVED, execRev.getVerdict());
        Assert.assertEquals(1, gateway.listExecutionReviews(sub.getSubmissionId()).size());

        // Agent MUST NOT be allowed to sign ContentPinnedConsent
        try {
            gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .approved(true)
                    .rationale("Agent attempting self-consent")
                    .build(), reviewer);
            Assert.fail(label + ": agent actor must not sign ContentPinnedConsent");
        } catch (HarnessValidationException expected) {
            Assert.assertNotNull(expected.getMessage());
        }

        // Human owner signs ContentPinnedConsent pinning exact submissionDigest
        ContentPinnedConsentRecord consent = gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(sub.getSubmissionId())
                .submissionDigest(sub.getSubmissionDigest())
                .approved(true)
                .rationale("Owner approves pinned digest")
                .build(), owner);
        Assert.assertTrue(consent.isApproved());
        Assert.assertEquals(1, gateway.listConsents(sub.getSubmissionId()).size());

        VersionedGovernanceSupport.GateSummary gates = gateway.evaluateSubmissionGates(sub.getSubmissionId());
        Assert.assertTrue(label + ": gates ready after review+consent: " + gates.getMissingGates(), gates.isReady());

        TaskRecord completed = gateway.completeTask(t1.getTaskId(), sub.getSubmissionId(), owner);
        Assert.assertEquals(TaskStatus.DONE, completed.getStatus());

        // 4. Delegated execution tokens: issue -> authorize -> revoke
        DelegatedExecutionTokenService tokenService = new DelegatedExecutionTokenService(store);
        DelegatedExecutionTokenRecord token = tokenService.issue(DelegatedExecutionTokenSpec.builder()
                .tokenId("dtok-" + label)
                .taskId(t2.getTaskId())
                .runtimeSessionId("sess-1")
                .allowedActions(new LinkedHashSet<String>(Arrays.asList("tool.run_tests")))
                .expiresAtEpochMs(10_000L)
                .rationale("Bounded test delegation")
                .build(), owner, 1_000L);
        AuthorizationDecision okDecision = tokenService.authorize(token.getTokenId(), "sess-1", "tool.run_tests", 2_000L);
        Assert.assertTrue(label + ": delegated action allowed", okDecision.isAllowed());
        AuthorizationDecision denyDecision = tokenService.authorize(token.getTokenId(), "sess-1", "tool.delete", 2_000L);
        Assert.assertFalse(label + ": unlisted action denied", denyDecision.isAllowed());
        tokenService.revoke(token.getTokenId(), owner, "done", 3_000L);
        Assert.assertFalse(label + ": revoked token denied",
                tokenService.authorize(token.getTokenId(), "sess-1", "tool.run_tests", 4_000L).isAllowed());

        // 5. CQRS events, projections & cursor pagination
        List<HarnessEventRecord> events = gateway.eventsSince(0L, 200);
        Assert.assertTrue(label + ": events recorded", events.size() >= 6);
        CursorPage<TaskRecord> page = gateway.listTasksPage(null, null, 1);
        Assert.assertEquals(1, page.getItems().size());
        Assert.assertTrue(page.isHasMore());
        CursorPage<TaskRecord> page2 = gateway.listTasksPage(null, page.getNextCursor(), 10);
        Assert.assertEquals(1, page2.getItems().size());
    }

    private void verifyZeroFullStateLoadOnHotPaths(JdbcHarnessStore delegate) {
        NoFullStateLoadSpy spy = new NoFullStateLoadSpy(delegate);
        HarnessActor owner = HarnessActor.owner("owner-spy");
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                spy, HarnessContract.builder().build(), HarnessActor.agent("agent-spy"));

        WorkRecord work = gateway.createWork(null, null, "Spy Work", "Verify 0 load() calls", null, owner);
        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .title("Spy Task").goal("Zero full-state loads").build(), owner);
        gateway.attachTaskToWork(work.getWorkId(), task.getTaskId(), owner);
        ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task.getTaskId()).inputSummary("slice").build(), owner);
        SubmissionRecord sub = gateway.submitTask(task.getTaskId(), exec.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("done").build(), HarnessActor.agent("agent-spy"));

        // Reset spy counter before exercising ALL hot read paths
        spy.resetLoadCount();

        gateway.getTask(task.getTaskId());
        gateway.listTasks();
        gateway.listRunnableTasks();
        gateway.getExecution(exec.getExecutionId());
        gateway.listExecutions();
        gateway.listSubmissionsForTask(task.getTaskId());
        gateway.listReviewsForSubmission(sub.getSubmissionId());
        gateway.evaluateSubmissionGates(sub.getSubmissionId());
        gateway.isApprovalGranted(exec.getExecutionId(), "bash", "c1", "{}");
        gateway.eventsSince(0L, 50);
        gateway.summarizeLineage(exec.getExecutionId());

        gateway.getAgendaQueryService().projectAgenda("owner-spy", null);
        gateway.getAgendaQueryService().explain(task.getTaskId());
        gateway.getAgendaQueryService().explain(sub.getSubmissionId());

        gateway.getGovernanceReviewService().listExecutionReviews(sub.getSubmissionId());
        gateway.getGovernanceReviewService().listConsents(sub.getSubmissionId());
        gateway.getGovernanceReviewService().listGateRuns(task.getTaskId());
        gateway.getGovernanceReviewService().listGateRunsForExecution(exec.getExecutionId());

        gateway.getExecutionCoordinationService().listSteers(exec.getExecutionId());
        gateway.getExecutionCoordinationService().getWorkProgress(work.getWorkId());
        gateway.getExecutionCoordinationService().listHandoffs(null);

        gateway.getKnowledgeLedgerService().listReadSet(exec.getExecutionId());
        gateway.getKnowledgeLedgerService().listAgentBlueprintVersions("coder");

        TaskSurfaceOverlapEngine.computeAgendaOverlaps(spy, null);
        TaskSurfaceOverlapEngine.buildResidentWakeDigest(spy, null);

        Assert.assertEquals("Guardrail #1: hot read paths must invoke store.load() 0 times",
                0, spy.getLoadCount());
    }

    /**
     * Delegating {@link HarnessIncrementalStore} spy counting every invocation of deprecated {@link #load()}.
     */
    private static final class NoFullStateLoadSpy implements HarnessIncrementalStore {

        private final JdbcHarnessStore delegate;
        private final AtomicInteger loadCount = new AtomicInteger(0);

        NoFullStateLoadSpy(JdbcHarnessStore delegate) {
            this.delegate = delegate;
        }

        void resetLoadCount() {
            loadCount.set(0);
        }

        int getLoadCount() {
            return loadCount.get();
        }

        @Override
        @SuppressWarnings("deprecation")
        public HarnessState load() {
            loadCount.incrementAndGet();
            return delegate.load();
        }

        @Override public HarnessState update(HarnessStateMutation mutation) { return delegate.update(mutation); }
        @Override public void close() { delegate.close(); }
        @Override public String getHarnessId() { return delegate.getHarnessId(); }
        @Override public String resolveTenantId() { return delegate.resolveTenantId(); }
        @Override public HarnessSqlDialect getDialect() { return delegate.getDialect(); }
        @Override public <T> T inReadTransaction(ReadTransactionAction<T> action) { return delegate.inReadTransaction(action); }
        @Override public <T> T inWriteTransaction(WriteTransactionAction<T> action) { return delegate.inWriteTransaction(action); }
        @Override public HarnessEntityRecord getEntity(String entityType, String entityId) { return delegate.getEntity(entityType, entityId); }
        @Override public List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter) { return delegate.listEntitiesByType(entityType, scopeKey, statusFilter); }
        @Override public List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId) { return delegate.listEntitiesByTask(entityType, taskId); }
        @Override public List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId) { return delegate.listEntitiesByExecution(entityType, executionId); }
        @Override public List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId) { return delegate.listEntitiesByRef(entityType, refId); }
        @Override public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String scopeKey, String statusFilter, String cursor, int limit) { return delegate.listEntitiesPage(entityType, scopeKey, statusFilter, cursor, limit); }
        @Override public RelationRecord getRelation(String relationId) { return delegate.getRelation(relationId); }
        @Override public List<RelationRecord> listRelations(String scopeKey) { return delegate.listRelations(scopeKey); }
        @Override public List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type) { return delegate.listRelationsFrom(fromKind, fromId, type); }
        @Override public List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type) { return delegate.listRelationsTo(toKind, toId, type); }
        @Override public LeaseRecord getLease(String leaseId) { return delegate.getLease(leaseId); }
        @Override public List<LeaseRecord> listLeasesByExecution(String executionId) { return delegate.listLeasesByExecution(executionId); }
        @Override public LeaseHeartbeatResult heartbeatLease(String executionId, String leaseId, long fencingToken, String workerId, long leaseDurationMillis) { return delegate.heartbeatLease(executionId, leaseId, fencingToken, workerId, leaseDurationMillis); }
        @Override public ClaimedLeaseSlot claimNextReadyLease(LeaseClaimRequest request) { return delegate.claimNextReadyLease(request); }
        @Override public List<ClaimedLeaseSlot> releaseExpiredActiveLeases(long nowEpochMs, int limit) { return delegate.releaseExpiredActiveLeases(nowEpochMs, limit); }
        @Override public void releaseLeaseRow(String leaseId, long releasedAtEpochMs) { delegate.releaseLeaseRow(leaseId, releasedAtEpochMs); }
        @Override public void requeueClaimedLease(ClaimedLeaseSlot slot, long releasedAtEpochMs) { delegate.requeueClaimedLease(slot, releasedAtEpochMs); }
        @Override public HarnessBlobRecord getBlob(String blobId) { return delegate.getBlob(blobId); }
        @Override public HarnessBlobRecord findBlobBySha256(String sha256) { return delegate.findBlobBySha256(sha256); }
        @Override public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) { return delegate.listBlobsByEntity(entityType, entityId); }
        @Override public void putBlob(HarnessBlobRecord blob) { delegate.putBlob(blob); }
        @Override public FleetNodeRecord getNode(String nodeId) { return delegate.getNode(nodeId); }
        @Override public List<FleetNodeRecord> listNodes(String statusFilter) { return delegate.listNodes(statusFilter); }
        @Override public void upsertNode(FleetNodeRecord node) { delegate.upsertNode(node); }
        @Override public MutationReceipt appendEventAndProject(HarnessEventRecord event) { return delegate.appendEventAndProject(event); }
        @Override public MutationReceipt appendEventAndProject(HarnessEventRecord event, String entityStatus, String entityPayloadJson) { return delegate.appendEventAndProject(event, entityStatus, entityPayloadJson); }
        @Override public List<HarnessEventRecord> listEventsSince(long afterSeq, int limit) { return delegate.listEventsSince(afterSeq, limit); }
        @Override public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String statusFilter, String cursor, int limit) { return delegate.listEntitiesPage(entityType, statusFilter, cursor, limit); }
        @Override public int rebuildEntitiesFromEvents() { return delegate.rebuildEntitiesFromEvents(); }
        @Override public WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch) { return delegate.claimWriterEpoch(nodeId, expectedEpoch); }
        @Override public WriterEpochFence currentWriterEpoch() { return delegate.currentWriterEpoch(); }
    }

    private static class SimpleMemoryHarnessStore implements HarnessStore {
        private HarnessState state;

        SimpleMemoryHarnessStore(String harnessId) {
            this.state = HarnessState.empty(harnessId);
            this.state.ensureCollections();
        }

        @Override
        @SuppressWarnings("deprecation")
        public synchronized HarnessState load() {
            return state.copy();
        }

        @Override
        public synchronized HarnessState update(HarnessStateMutation mutation) {
            HarnessState next = mutation.apply(state.copy());
            next.ensureCollections();
            next.setVersion(state.getVersion() + 1L);
            this.state = next.copy();
            return this.state.copy();
        }
    }
}
