package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncConflict;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncConflictPolicy;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncResolution;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionClaimRequest;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionOutcomeRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;
import io.github.lnyocly.ai4j.harness.fleet.TakeoverOrphanRequest;
import io.github.lnyocly.ai4j.harness.fleet.ThreeWayEntityMerger;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeRequest;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeResult;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * W09 recurrence gate covering:
 * (1) stale leaseEpoch rejected with EPOCH_FENCED and archived without overwriting newer conclusions,
 *     while edge worker preserves local code/branch and emits a structured takeover conflict record;
 * (2) composite key (executionId, leaseEpoch, sourceEventId) persisted on outbox and deduplicated strictly
 *     across 3x offline replays;
 * (3) ACCEPTED_SYNCING blocks duplicate submission until projection catches up;
 * (4) concurrent description/spec edits trigger ThreeWayEntityMerger DETECT_AND_REPORT with authors & diff.
 */
public class W09LeaseFencingAndOutboxTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void staleEpochOutboxReconnectPreservesLocalFilesRecordsTakeoverConflictAndArchivesHistory() throws Exception {
        Path stateDir = temporaryFolder.newFolder("w09-stale-edge-state").toPath();
        Path localRepoDir = temporaryFolder.newFolder("w09-local-branch-work").toPath();
        Path localCodeFile = localRepoDir.resolve("MyPatch.java");
        Files.write(localCodeFile, "// uncommitted local work that must stay intact".getBytes(StandardCharsets.UTF_8));

        HarnessCommandGateway gw = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(temporaryFolder.newFolder("w09_e2e_store").toPath())
                        .harnessId("w09_e2e").build()),
                null, HarnessActor.agent("center"));
        final FleetCenterService center = new FleetCenterService(gw);
        EdgeJoinResponse oldJoin = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("edge-laptop").displayName("Dev Laptop").build());
        EdgeJoinResponse newJoin = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("edge-workstation").displayName("Backup Workstation").build());

        HarnessActor owner = HarnessActor.owner("human:owner");
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-t14").scopeKey("w09").title("Fix fencing").build(), owner);
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-t14").taskId(task.getTaskId()).scopeKey("w09").build());

        ExecutionRecord oldClaim = center.claimExecution(ExecutionClaimRequest.builder()
                .nodeId("edge-laptop").credentialToken(oldJoin.getCredentialToken())
                .executionId(exec.getExecutionId()).workerId("worker-laptop").leaseDurationMillis(60_000L).build());
        long staleEpoch = oldClaim.getFencingToken();

        // While edge-laptop is offline, center unregisters it and edge-workstation takes over and succeeds
        UnregisterNodeResult unreg = center.unregisterNode(UnregisterNodeRequest.builder()
                .nodeId("edge-laptop").force(true).reason("network partition").actor(owner).build());
        ExecutionRecord newClaim = center.takeoverOrphan(TakeoverOrphanRequest.builder()
                .exportId(unreg.getOrphanExports().get(0).getExportId())
                .targetNodeId("edge-workstation")
                .credentialToken(newJoin.getCredentialToken())
                .workerId("worker-workstation")
                .leaseDurationMillis(60_000L)
                .actor(owner)
                .build());
        long currentEpoch = newClaim.getFencingToken();
        Assert.assertTrue(currentEpoch > staleEpoch);

        center.persistOutcome(ExecutionOutcomeRequest.builder()
                .nodeId("edge-workstation")
                .credentialToken(newJoin.getCredentialToken())
                .leaseEpoch(currentEpoch)
                .sourceEventId("ws-done-1")
                .outcome(HarnessExecutionOutcome.builder()
                        .executionId(exec.getExecutionId())
                        .leaseId(newClaim.getLeaseId())
                        .fencingToken(currentEpoch)
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("WORKSTATION_FINAL_RESULT")
                        .build())
                .build());

        // Offline edge-laptop enqueues its stale outcome in local disk outbox with composite key
        Map<String, Object> cpState = new LinkedHashMap<String, Object>();
        cpState.put("taskId", task.getTaskId());
        cpState.put("localBranch", "feature/w09-local");
        cpState.put("sourceEventId", "laptop-outcome-1");

        EdgeOutcomeOutbox preOutbox = new EdgeOutcomeOutbox(stateDir, 50L, 500L);
        EdgeOutcomeOutbox.OutboxEntry queued = preOutbox.enqueue("edge-laptop", HarnessExecutionOutcome.builder()
                .executionId(exec.getExecutionId())
                .leaseId(oldClaim.getLeaseId())
                .fencingToken(staleEpoch)
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("STALE_LAPTOP_RESULT")
                .checkpointState(cpState)
                .build(), "laptop-outcome-1", 10_000L);

        String expectedKey = LeaseEpochFencingSupport.compositeEventKey(
                exec.getExecutionId(), staleEpoch, "laptop-outcome-1");
        Assert.assertEquals(expectedKey, queued.getIdempotencyKey());
        Assert.assertEquals(staleEpoch, queued.getLeaseEpoch());
        Assert.assertEquals("laptop-outcome-1", queued.getSourceEventId());

        // edge-laptop reconnects to center and flushes outbox
        final EdgeJoinResponse reJoin = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("edge-laptop").displayName("Dev Laptop").build());
        FleetEdgeWorkerRunner.EdgeCenterClient centerBridge = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override
            public boolean ensureReady() { return true; }
            @Override
            public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) {
                return Collections.emptyList();
            }
            @Override
            public void heartbeat(String n, String e, String l, long f, long d, int p) {}
            @Override
            public void reportOutcome(String n, String idempotencyKey, HarnessExecutionOutcome outcome, int p) {
                center.persistOutcome(ExecutionOutcomeRequest.builder()
                        .nodeId(n)
                        .credentialToken(reJoin.getCredentialToken())
                        .leaseEpoch(outcome.getFencingToken())
                        .sourceEventId("laptop-outcome-1")
                        .idempotencyKey(idempotencyKey)
                        .outcome(outcome)
                        .build());
            }
            @Override
            public void close() {}
        };

        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-laptop", "Dev Laptop", Collections.<String>emptyList(),
                50L, 60_000L, 5_000L, 1, stateDir, 50L, 500L,
                centerBridge,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("noop", "noop", null);
                    }
                },
                new AtomicLong(20_000L)::get)) {
            int delivered = runner.flushOutboxOnce();
            Assert.assertEquals("Fenced entry must not count as delivered", 0, delivered);
            Assert.assertEquals("Fenced entry removed from retry queue", 0, runner.getOutbox().size());
            Assert.assertEquals(Long.valueOf(1L), runner.statusSnapshot().get("fencedCount"));
            Assert.assertEquals(Integer.valueOf(1), runner.statusSnapshot().get("pendingConflictCount"));

            // Structured takeover conflict persisted with takeover details & localWorkPreserved=true
            List<EdgeFencingConflictSupport.EdgeSyncConflictRecord> conflicts = runner.listConflicts();
            Assert.assertEquals(1, conflicts.size());
            EdgeFencingConflictSupport.EdgeSyncConflictRecord conflict = conflicts.get(0);
            Assert.assertEquals("EPOCH_FENCED", conflict.getCode());
            Assert.assertEquals(exec.getExecutionId(), conflict.getExecutionId());
            Assert.assertEquals(staleEpoch, conflict.getStaleLeaseEpoch());
            Assert.assertEquals(currentEpoch, conflict.getCurrentLeaseEpoch());
            Assert.assertEquals("edge-workstation", conflict.getTakenOverByNodeId());
            Assert.assertEquals("feature/w09-local", conflict.getLocalBranch());
            Assert.assertTrue(conflict.isLocalWorkPreserved());
            Assert.assertNotNull(conflict.getArchiveId());
        }

        // Local code file MUST stay completely untouched
        Assert.assertTrue(Files.exists(localCodeFile));
        Assert.assertEquals("// uncommitted local work that must stay intact",
                new String(Files.readAllBytes(localCodeFile), StandardCharsets.UTF_8));

        // Center execution MUST preserve authoritative workstation conclusion + archive stale outcome
        ExecutionRecord currentExec = gw.getState().getExecutions().get(exec.getExecutionId());
        Assert.assertEquals(ExecutionStatus.SUCCEEDED, currentExec.getStatus());
        Assert.assertEquals("WORKSTATION_FINAL_RESULT", currentExec.getOutputText());
        List<LeaseEpochFencingSupport.FencedWriteRecord> archived = center.listFencedHistory(exec.getExecutionId());
        Assert.assertEquals(1, archived.size());
        Assert.assertEquals("STALE_LAPTOP_RESULT", archived.get(0).getPayload().get("outputText"));
    }

    @Test
    public void acceptedSyncingBlocksDuplicateSubmissionAcrossFlushesUntilProjectionCatchesUp() throws Exception {
        Path stateDir = temporaryFolder.newFolder("w09-accepted-syncing").toPath();
        final AtomicInteger submitCalls = new AtomicInteger(0);
        final List<String> transmittedKeys = new CopyOnWriteArrayList<String>();
        final AtomicLong clock = new AtomicLong(50_000L);

        EdgeOutcomeOutbox pre = new EdgeOutcomeOutbox(stateDir, 50L, 500L);
        pre.enqueue("edge-1", HarnessExecutionOutcome.builder()
                .executionId("exec-sync-1")
                .leaseId("lease-sync-1")
                .fencingToken(3L)
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("ok")
                .build(), "src-sync-1", clock.get());

        FleetEdgeWorkerRunner.EdgeCenterClient laggingProjectionClient = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override
            public boolean ensureReady() { return true; }
            @Override
            public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) {
                return Collections.emptyList();
            }
            @Override
            public void heartbeat(String n, String e, String l, long f, long d, int p) {}
            @Override
            public void reportOutcome(String n, String idempotencyKey, HarnessExecutionOutcome outcome, int p) {
                submitCalls.incrementAndGet();
                transmittedKeys.add(idempotencyKey);
                throw new EdgeFencingConflictSupport.AcceptedSyncingException(42L, "Accepted at seq 42, projection syncing");
            }
            @Override
            public void close() {}
        };

        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-1", "Edge 1", Collections.<String>emptyList(),
                50L, 60_000L, 5_000L, 1, stateDir, 50L, 500L,
                laggingProjectionClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                },
                clock::get)) {
            runner.flushOutboxOnce();
            Assert.assertEquals(1, submitCalls.get());
            Assert.assertEquals("edge-evt:exec-sync-1:3:src-sync-1", transmittedKeys.get(0));
            Assert.assertEquals(1, runner.listAcceptedSyncingEntries().size());
            Assert.assertEquals(Integer.valueOf(1), runner.statusSnapshot().get("acceptedSyncingCount"));

            // Repeated reconnect / flush ticks MUST NOT duplicate-submit while ACCEPTED_SYNCING!
            clock.addAndGet(5_000L);
            runner.flushOutboxOnce();
            runner.flushOutboxOnce();
            runner.pollOnce();
            Assert.assertEquals("ACCEPTED_SYNCING must block duplicate submission", 1, submitCalls.get());

            // Projection not caught up yet (seq 41 < 42) -> stays in ACCEPTED_SYNCING
            Assert.assertEquals(0, runner.confirmProjectionSynced(41L));
            Assert.assertEquals(1, runner.listAcceptedSyncingEntries().size());

            // Projection catches up (seq 42 >= 42) -> cleanly settled and removed from outbox
            Assert.assertEquals(1, runner.confirmProjectionSynced(42L));
            Assert.assertEquals(0, runner.listAcceptedSyncingEntries().size());
            Assert.assertEquals(0, runner.getOutbox().size());
        }
    }

    @Test
    public void compositeKeyDedupReplay3xAndThreeWayConflictDetection() throws Exception {
        HarnessCommandGateway gw = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(temporaryFolder.newFolder("w09_dedup_store").toPath())
                        .harnessId("w09_dedup_3way").build()),
                null, HarnessActor.agent("center"));
        FleetCenterService center = new FleetCenterService(gw);
        EdgeJoinResponse join = center.edgeJoin(EdgeJoinRequest.builder().nodeId("edge-d").build());
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-d1").scopeKey("s").title("T15").build(), HarnessActor.owner("human:owner"));
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-d1").taskId(task.getTaskId()).scopeKey("s").build());
        ExecutionRecord claimed = center.claimExecution(ExecutionClaimRequest.builder()
                .nodeId("edge-d").credentialToken(join.getCredentialToken())
                .executionId(exec.getExecutionId()).workerId("w-d").leaseDurationMillis(60_000L).build());

        List<LeaseEpochFencingSupport.EdgeProgressEvent> events = Arrays.asList(
                LeaseEpochFencingSupport.EdgeProgressEvent.builder()
                        .executionId(exec.getExecutionId()).taskId(task.getTaskId())
                        .leaseId(claimed.getLeaseId()).leaseEpoch(claimed.getFencingToken())
                        .sourceEventId("ev-1").kind(LeaseEpochFencingSupport.KIND_EVIDENCE)
                        .summary("Gate passed").build()
        );
        for (int i = 0; i < 3; i++) {
            LeaseEpochFencingSupport.EdgeCatchupResult res = center.ingestOfflineEvents(
                    "edge-d", join.getCredentialToken(), events, -1L);
            Assert.assertEquals(i == 0 ? 1 : 0, res.getAcceptedCount());
            Assert.assertEquals(i == 0 ? 0 : 1, res.getDeduplicatedCount());
        }
        int evidenceCount = 0;
        for (EvidenceRecord rec : gw.getState().getEvidence().values()) {
            if (exec.getExecutionId().equals(rec.getExecutionId())) {
                evidenceCount++;
            }
        }
        Assert.assertEquals(1, evidenceCount);

        // Three-way merge on concurrent description edit triggers DETECT_AND_REPORT
        HarnessEntityRecord base = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-d1").entityVersion(1L)
                .status("ACTIVE").payloadJson("{\"description\":\"base\",\"updatedBy\":\"owner\"}").build();
        HarnessEntityRecord local = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-d1").entityVersion(2L)
                .status("ACTIVE").payloadJson("{\"description\":\"local edit\",\"updatedBy\":\"alice\"}").build();
        HarnessEntityRecord remote = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-d1").entityVersion(2L)
                .status("ACTIVE").payloadJson("{\"description\":\"remote edit\",\"updatedBy\":\"bob\"}").build();
        ThreeWayEntityMerger.MergeOutcome merged = ThreeWayEntityMerger.merge(
                base, local, remote, EdgeSyncConflictPolicy.DETECT_AND_REPORT);
        Assert.assertEquals(EdgeSyncResolution.Action.CONFLICT, merged.getAction());
        EdgeSyncConflict c = merged.getConflicts().get(0);
        Assert.assertEquals("description", c.getField());
        Assert.assertEquals("local edit", c.getLocalValue());
        Assert.assertEquals("remote edit", c.getRemoteValue());
        Assert.assertEquals("alice", c.getLocalAuthor());
        Assert.assertEquals("bob", c.getRemoteAuthor());
        Assert.assertNotNull(c.getDiffSummary());
    }
}
