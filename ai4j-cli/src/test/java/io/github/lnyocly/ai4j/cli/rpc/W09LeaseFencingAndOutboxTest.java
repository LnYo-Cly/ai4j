package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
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
import io.github.lnyocly.ai4j.harness.fleet.InMemoryFleetTransport;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;
import io.github.lnyocly.ai4j.harness.fleet.TakeoverOrphanRequest;
import io.github.lnyocly.ai4j.harness.fleet.ThreeWayEntityMerger;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeRequest;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeResult;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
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

    @Test
    public void flushOutboxDeliversOfflineProgressAndEvidenceWithDedupFencingAndTransientRetry() throws Exception {
        Path stateDir = temporaryFolder.newFolder("w09-f2-progress-evidence").toPath();
        HarnessCommandGateway gw = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(temporaryFolder.newFolder("w09_f2_center").toPath())
                        .harnessId("w09_f2_center").build()),
                null, HarnessActor.agent("center"));
        final FleetCenterService center = new FleetCenterService(gw);
        InMemoryFleetTransport transport = new InMemoryFleetTransport(center);
        FleetEdgeCenterClients.LegacyFleetTransportEdgeClient edgeClient =
                new FleetEdgeCenterClients.LegacyFleetTransportEdgeClient(
                        "edge-f2", "Edge F2", Collections.singletonList("java"), transport);
        Assert.assertTrue(edgeClient.ensureReady());

        HarnessActor owner = HarnessActor.owner("human:owner");
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-f2").scopeKey("s-f2").title("F2 offline events")
                .requiredTags(Collections.singletonList("java")).build(), owner);
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-f2").taskId(task.getTaskId()).scopeKey("s-f2")
                .requiredTags(Collections.singletonList("java")).build());
        List<ExecutionRecord> claimedList = edgeClient.claimExecutions(
                "edge-f2", "worker-f2", Collections.singletonList("java"), 1, 60_000L, 1);
        Assert.assertEquals(1, claimedList.size());
        long activeEpoch = claimedList.get(0).getFencingToken();

        final AtomicLong clock = new AtomicLong(100_000L);
        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "in-memory://center", "edge-f2", "Edge F2", Collections.singletonList("java"),
                50L, 60_000L, 5_000L, 1, stateDir, 50L, 500L,
                edgeClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                },
                clock::get)) {
            Map<String, Object> progPayload = new LinkedHashMap<String, Object>();
            progPayload.put("taskId", task.getTaskId());
            progPayload.put("leaseId", claimedList.get(0).getLeaseId());
            progPayload.put("summary", "Step 1 offline progress");
            progPayload.put("localBranch", "feature/f2-local");
            runner.getOutbox().enqueueProgressOrEvidence(
                    "edge-f2", exec.getExecutionId(), activeEpoch, "prog-evt-1",
                    EdgeOutcomeOutbox.KIND_PROGRESS, progPayload, clock.get());

            Map<String, Object> evPayload = new LinkedHashMap<String, Object>();
            evPayload.put("taskId", task.getTaskId());
            evPayload.put("leaseId", claimedList.get(0).getLeaseId());
            evPayload.put("summary", "JUnit passed offline");
            evPayload.put("detail", "target/surefire-reports/w09.xml");
            evPayload.put("evidenceKind", "test_report");
            runner.getOutbox().enqueueProgressOrEvidence(
                    "edge-f2", exec.getExecutionId(), activeEpoch, "ev-evt-1",
                    EdgeOutcomeOutbox.KIND_EVIDENCE, evPayload, clock.get());

            Assert.assertEquals(2, runner.getOutbox().size());
            int delivered = runner.flushOutboxOnce();
            Assert.assertEquals("Both PROGRESS and EVIDENCE entries must deliver", 2, delivered);
            Assert.assertEquals("Outbox must be empty after flush", 0, runner.getOutbox().size());
            Assert.assertEquals(Integer.valueOf(0), runner.statusSnapshot().get("outboxPendingCount"));

            List<HarnessEventRecord> syncedEvents = LeaseEpochFencingSupport.listSyncedExecutionEvents(gw, exec.getExecutionId());
            Assert.assertEquals(2, syncedEvents.size());

            // Replay exact same keys -> idempotently deduplicated on center (still strictly 2 events, 1 evidence)
            clock.addAndGet(10L);
            runner.getOutbox().enqueueProgressOrEvidence(
                    "edge-f2", exec.getExecutionId(), activeEpoch, "prog-evt-1",
                    EdgeOutcomeOutbox.KIND_PROGRESS, progPayload, clock.get());
            runner.getOutbox().enqueueProgressOrEvidence(
                    "edge-f2", exec.getExecutionId(), activeEpoch, "ev-evt-1",
                    EdgeOutcomeOutbox.KIND_EVIDENCE, evPayload, clock.get());
            Assert.assertEquals(2, runner.flushOutboxOnce());
            Assert.assertEquals(0, runner.getOutbox().size());
            Assert.assertEquals(2, LeaseEpochFencingSupport.listSyncedExecutionEvents(gw, exec.getExecutionId()).size());
            int evidenceCount = 0;
            for (EvidenceRecord er : gw.getState().getEvidence().values()) {
                if (exec.getExecutionId().equals(er.getExecutionId())) {
                    evidenceCount++;
                }
            }
            Assert.assertEquals("Evidence must be persisted strictly once across replay", 1, evidenceCount);

            // Takeover raises epoch; stale offline PROGRESS entry must be fenced, recorded as conflict, and cleared from outbox
            EdgeJoinResponse takeoverNode = center.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-takeover").displayName("Takeover").tags(Collections.singletonList("java")).build());
            UnregisterNodeResult unreg = center.unregisterNode(UnregisterNodeRequest.builder()
                    .nodeId("edge-f2").force(true).reason("offline").actor(owner).build());
            center.takeoverOrphan(TakeoverOrphanRequest.builder()
                    .exportId(unreg.getOrphanExports().get(0).getExportId())
                    .targetNodeId("edge-takeover").credentialToken(takeoverNode.getCredentialToken())
                    .workerId("worker-takeover").leaseDurationMillis(60_000L).actor(owner).build());
            // Re-join stale edge node so transport auth succeeds and fencing triggers
            FleetEdgeCenterClients.LegacyFleetTransportEdgeClient rejoinedClient =
                    new FleetEdgeCenterClients.LegacyFleetTransportEdgeClient(
                            "edge-f2", "Edge F2", Collections.singletonList("java"), transport);
            Assert.assertTrue(rejoinedClient.ensureReady());

            Path fencedStateDir = temporaryFolder.newFolder("w09-f2-fenced").toPath();
            try (FleetEdgeWorkerRunner fencedRunner = new FleetEdgeWorkerRunner(
                    "in-memory://center", "edge-f2", "Edge F2", Collections.singletonList("java"),
                    50L, 60_000L, 5_000L, 1, fencedStateDir, 50L, 500L,
                    rejoinedClient,
                    new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                        @Override
                        public FleetEdgeWorkerRunner.ExecutionOutput execute(
                                ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                            return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                        }
                    },
                    clock::get)) {
                clock.addAndGet(20L);
                fencedRunner.getOutbox().enqueueProgressOrEvidence(
                        "edge-f2", exec.getExecutionId(), activeEpoch, "prog-stale-after-takeover",
                        EdgeOutcomeOutbox.KIND_PROGRESS, progPayload, clock.get());
                Assert.assertEquals(0, fencedRunner.flushOutboxOnce());
                Assert.assertEquals(0, fencedRunner.getOutbox().size());
                Assert.assertEquals(Long.valueOf(1L), fencedRunner.statusSnapshot().get("fencedCount"));
                Assert.assertEquals(1, fencedRunner.listConflicts().size());
                EdgeFencingConflictSupport.EdgeSyncConflictRecord rec = fencedRunner.listConflicts().get(0);
                Assert.assertEquals("EPOCH_FENCED", rec.getCode());
                Assert.assertEquals(task.getTaskId(), rec.getTaskId());
                Assert.assertEquals("feature/f2-local", rec.getLocalBranch());
                Assert.assertEquals("edge-takeover", rec.getTakenOverByNodeId());
                Assert.assertTrue(rec.isLocalWorkPreserved());
            }
        }

        // Transient network failure must retain PROGRESS/EVIDENCE in outbox for retry (zero data loss)
        Path retryDir = temporaryFolder.newFolder("w09-f2-retry").toPath();
        final AtomicInteger attempts = new AtomicInteger(0);
        FleetEdgeWorkerRunner.EdgeCenterClient flakyClient = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override public boolean ensureReady() { return true; }
            @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
            @Override public void heartbeat(String n, String e, String l, long f, long d, int p) {}
            @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) {}
            @Override
            public void reportProgressOrEvidence(String n, String k, String e, long ep, String src, String kind, Map<String, Object> pl, int p) throws Exception {
                if (attempts.incrementAndGet() == 1) {
                    throw new IOException("simulated transient disconnect");
                }
            }
            @Override public void close() {}
        };
        try (FleetEdgeWorkerRunner retryRunner = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-retry", "Retry", Collections.<String>emptyList(),
                50L, 60_000L, 5_000L, 1, retryDir, 50L, 500L, flakyClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord e, FleetEdgeWorkerRunner.ExecutionContext c) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                }, clock::get)) {
            retryRunner.getOutbox().enqueueProgressOrEvidence(
                    "edge-retry", "exec-retry", 2L, "ev-retry-1", EdgeOutcomeOutbox.KIND_EVIDENCE,
                    Collections.<String, Object>singletonMap("summary", "must retry"), clock.get());
            Assert.assertEquals(0, retryRunner.flushOutboxOnce());
            Assert.assertEquals("Transient failure must keep entry pending", 1, retryRunner.getOutbox().size());
            clock.addAndGet(500L);
            Assert.assertEquals(1, retryRunner.flushOutboxOnce());
            Assert.assertEquals(0, retryRunner.getOutbox().size());
        }
    }

    @Test
    public void httpControlPlaneEdgeClientRoundTripsAcceptedSyncingStructured409AndEvents() throws Exception {
        final List<String> seenBodies = new CopyOnWriteArrayList<String>();
        final AtomicInteger mode = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/outcome", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                seenBodies.add(readAll(ex.getRequestBody()));
                int m = mode.get();
                byte[] resp;
                int status;
                if (m == 0) {
                    status = 200;
                    resp = "{\"syncState\":\"ACCEPTED_SYNCING\",\"acceptedEventSeq\":77,\"message\":\"awaiting projection\"}"
                            .getBytes(StandardCharsets.UTF_8);
                } else {
                    status = 409;
                    resp = ("{\"errorCode\":\"EPOCH_FENCED\",\"archiveId\":\"fenced_n1\",\"executionId\":\"exec-n1\","
                            + "\"taskId\":\"task-n1\",\"staleLeaseEpoch\":2,\"currentLeaseEpoch\":5,"
                            + "\"currentOwnerNodeId\":\"edge-owner-2\",\"currentOwnerWorkerId\":\"worker-2\","
                            + "\"localWorkPreserved\":true,\"message\":\"stale epoch 2 fenced by 5\"}")
                            .getBytes(StandardCharsets.UTF_8);
                }
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(status, resp.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(resp);
                }
            }
        });
        server.createContext("/api/harness/edge/events", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                seenBodies.add(readAll(ex.getRequestBody()));
                byte[] resp = "{\"accepted\":true,\"syncState\":\"SYNCED\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(resp);
                }
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(baseUrl, "/api/harness", "t1", "edge-n1", "tok-1", 1);
        try {
            HarnessExecutionOutcome outcome = HarnessExecutionOutcome.builder()
                    .executionId("exec-n1").leaseId("lease-n1").fencingToken(2L)
                    .operationId("src-n1").status(ExecutionStatus.SUCCEEDED).outputText("done").build();
            try {
                client.reportOutcome("edge-n1", "edge-evt:exec-n1:2:src-n1", outcome, 1);
                Assert.fail("Expected AcceptedSyncingException");
            } catch (EdgeFencingConflictSupport.AcceptedSyncingException ex) {
                Assert.assertEquals(77L, ex.getAcceptedEventSeq());
            }
            Assert.assertTrue(seenBodies.get(0).contains("\"leaseEpoch\":2"));
            Assert.assertTrue(seenBodies.get(0).contains("\"sourceEventId\":\"src-n1\""));

            mode.set(1);
            try {
                client.reportOutcome("edge-n1", "edge-evt:exec-n1:2:src-n1", outcome, 1);
                Assert.fail("Expected LeaseEpochFencedException");
            } catch (LeaseEpochFencingSupport.LeaseEpochFencedException ex) {
                Assert.assertNotNull(ex.getArchivedRecord());
                Assert.assertEquals("fenced_n1", ex.getArchivedRecord().getArchiveId());
                Assert.assertEquals("edge-owner-2", ex.getArchivedRecord().getCurrentOwnerNodeId());
                Assert.assertEquals(2L, ex.getArchivedRecord().getStaleLeaseEpoch());
                Assert.assertEquals(5L, ex.getArchivedRecord().getCurrentLeaseEpoch());
                Assert.assertTrue(ex.getArchivedRecord().isLocalWorkPreserved());
            }

            client.reportProgressOrEvidence("edge-n1", "edge-evt:exec-n1:5:prog-9", "exec-n1", 5L,
                    "prog-9", EdgeOutcomeOutbox.KIND_PROGRESS,
                    Collections.<String, Object>singletonMap("summary", "progress synced"), 1);
            Assert.assertTrue(seenBodies.get(2).contains("\"sourceEventId\":\"prog-9\""));
            Assert.assertTrue(seenBodies.get(2).contains("\"leaseEpoch\":5"));
        } finally {
            client.close();
            server.stop(0);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
