package io.github.lnyocly.ai4j.harness.fleet;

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
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * W09 verification suite for lease-epoch fencing (HTTP 409 EPOCH_FENCED + historical archival),
 * composite-key {@code (executionId, leaseEpoch, sourceEventId)} offline event deduplication,
 * and three-way editable description/spec conflict detection via {@link ThreeWayEntityMerger}.
 */
public class W09FleetFencingAndThreeWayTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private HarnessCommandGateway newGateway(String id) throws Exception {
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(temporaryFolder.newFolder(id).toPath())
                .harnessId(id)
                .build());
        return new HarnessCommandGateway(store, null, HarnessActor.agent("center"));
    }

    @Test
    public void staleLeaseEpochOutcomeIsRejectedWith409ArchivedAndNeverOverwritesNewerConclusion() throws Exception {
        HarnessCommandGateway gw = newGateway("w09_fencing");
        FleetCenterService center = new FleetCenterService(gw);
        HttpFleetServer httpServer = new HttpFleetServer(center, "127.0.0.1", 0);
        httpServer.start();
        try {
            EdgeJoinResponse nodeA = center.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-old").displayName("Old Laptop").tags(Collections.singletonList("java")).build());
            EdgeJoinResponse nodeB = center.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-new").displayName("Takeover Workstation").tags(Collections.singletonList("java")).build());

            HarnessActor owner = HarnessActor.owner("human:owner");
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-w09-fence")
                    .scopeKey("scope-w09")
                    .title("Verify lease epoch fencing")
                    .goal("Ensure stale epoch cannot overwrite newer execution")
                    .requiredTags(Collections.singletonList("java"))
                    .build(), owner);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-w09-fence")
                    .taskId(task.getTaskId())
                    .scopeKey("scope-w09")
                    .requiredTags(Collections.singletonList("java"))
                    .build());

            // 1. Old node claims execution at leaseEpoch 1
            ExecutionRecord claimedOld = center.claimExecution(ExecutionClaimRequest.builder()
                    .nodeId("edge-old")
                    .credentialToken(nodeA.getCredentialToken())
                    .executionId(exec.getExecutionId())
                    .workerId("worker-old")
                    .leaseDurationMillis(60_000L)
                    .build());
            long oldEpoch = claimedOld.getFencingToken();
            Assert.assertTrue(oldEpoch > 0L);

            // 2. Old node goes offline; center forces unregister & new node takes over at leaseEpoch > oldEpoch
            UnregisterNodeResult unreg = center.unregisterNode(UnregisterNodeRequest.builder()
                    .nodeId("edge-old").force(true).reason("offline timeout").actor(owner).build());
            Assert.assertEquals(1, unreg.getOrphanExports().size());
            ExecutionRecord takenOver = center.takeoverOrphan(TakeoverOrphanRequest.builder()
                    .exportId(unreg.getOrphanExports().get(0).getExportId())
                    .targetNodeId("edge-new")
                    .credentialToken(nodeB.getCredentialToken())
                    .workerId("worker-new")
                    .leaseDurationMillis(60_000L)
                    .actor(owner)
                    .build());
            long newEpoch = takenOver.getFencingToken();
            Assert.assertTrue("New takeover epoch must exceed old epoch", newEpoch > oldEpoch);

            // 3. New node finishes and writes authoritative conclusion
            ExecutionRecord authoritative = center.persistOutcome(ExecutionOutcomeRequest.builder()
                    .nodeId("edge-new")
                    .credentialToken(nodeB.getCredentialToken())
                    .leaseEpoch(newEpoch)
                    .sourceEventId("evt-final-new")
                    .outcome(HarnessExecutionOutcome.builder()
                            .executionId(exec.getExecutionId())
                            .leaseId(takenOver.getLeaseId())
                            .fencingToken(newEpoch)
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("AUTHORITATIVE_NEW_CONCLUSION")
                            .checkpointSummary("Completed cleanly on edge-new")
                            .build())
                    .build());
            Assert.assertEquals(ExecutionStatus.SUCCEEDED, authoritative.getStatus());
            Assert.assertEquals("AUTHORITATIVE_NEW_CONCLUSION", authoritative.getOutputText());

            // 4. Old node reconnects (re-joins to get fresh transport token) and tries to submit STALE leaseEpoch outcome over HTTP!
            EdgeJoinResponse rejoinedOld = center.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-old").displayName("Old Laptop").tags(Collections.singletonList("java")).build());
            ExecutionOutcomeRequest staleOutcomeReq = ExecutionOutcomeRequest.builder()
                    .nodeId("edge-old")
                    .credentialToken(rejoinedOld.getCredentialToken())
                    .leaseEpoch(oldEpoch)
                    .sourceEventId("evt-stale-outcome")
                    .outcome(HarnessExecutionOutcome.builder()
                            .executionId(exec.getExecutionId())
                            .leaseId(claimedOld.getLeaseId())
                            .fencingToken(oldEpoch)
                            .status(ExecutionStatus.FAILED)
                            .error("STALE_SHOULD_NEVER_OVERWRITE")
                            .outputText("STALE_OLD_OUTPUT")
                            .build())
                    .build();

            HttpURLConnection conn = (HttpURLConnection) new URL(httpServer.getBaseUrl() + "/fleet/executions/outcome").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(HarnessJson.toJson(staleOutcomeReq).getBytes(StandardCharsets.UTF_8));
            }
            Assert.assertEquals("HTTP 409 must be returned for stale leaseEpoch", 409, conn.getResponseCode());
            String errBody = readStream(conn.getErrorStream());
            Map<String, Object> errJson = HarnessJson.parseMap(errBody);
            Assert.assertEquals(FleetCenterService.ERROR_EPOCH_FENCED, errJson.get("errorCode"));
            Assert.assertEquals(Boolean.TRUE, errJson.get("localWorkPreserved"));
            Assert.assertEquals("edge-new", errJson.get("currentOwnerNodeId"));
            Assert.assertEquals(Long.valueOf(oldEpoch), Long.valueOf(((Number) errJson.get("staleLeaseEpoch")).longValue()));
            Assert.assertEquals(Long.valueOf(newEpoch), Long.valueOf(((Number) errJson.get("currentLeaseEpoch")).longValue()));
            Assert.assertNotNull(errJson.get("archiveId"));

            // 5. Authoritative conclusion MUST remain completely untouched
            ExecutionRecord afterStale = gw.getState().getExecutions().get(exec.getExecutionId());
            Assert.assertEquals(ExecutionStatus.SUCCEEDED, afterStale.getStatus());
            Assert.assertEquals("AUTHORITATIVE_NEW_CONCLUSION", afterStale.getOutputText());
            Assert.assertNull(afterStale.getError());

            // 6. Stale write MUST be archived under historical fenced execution history
            List<LeaseEpochFencingSupport.FencedWriteRecord> history = center.listFencedHistory(exec.getExecutionId());
            Assert.assertEquals(1, history.size());
            Assert.assertEquals(LeaseEpochFencingSupport.KIND_OUTCOME, history.get(0).getKind());
            Assert.assertEquals(oldEpoch, history.get(0).getStaleLeaseEpoch());
            Assert.assertEquals(newEpoch, history.get(0).getCurrentLeaseEpoch());
            Assert.assertEquals("edge-new", history.get(0).getCurrentOwnerNodeId());
            Assert.assertEquals("STALE_OLD_OUTPUT", history.get(0).getPayload().get("outputText"));
        } finally {
            httpServer.close();
        }
    }

    @Test
    public void offlineProgressAndEvidenceReplayThreeTimesAppendsExactlyOnceAndReportsAcceptedSyncing() throws Exception {
        HarnessCommandGateway gw = newGateway("w09_dedup");
        FleetCenterService center = new FleetCenterService(gw);
        EdgeJoinResponse join = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("edge-offline").displayName("Offline Node").build());
        HarnessActor owner = HarnessActor.owner("human:owner");
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-w09-dedup").scopeKey("scope-dedup").title("Offline dedup").build(), owner);
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-w09-dedup").taskId(task.getTaskId()).scopeKey("scope-dedup").build());
        ExecutionRecord claimed = center.claimExecution(ExecutionClaimRequest.builder()
                .nodeId("edge-offline").credentialToken(join.getCredentialToken())
                .executionId(exec.getExecutionId()).workerId("w-offline").leaseDurationMillis(60_000L).build());

        long epoch = claimed.getFencingToken();
        List<LeaseEpochFencingSupport.EdgeProgressEvent> batch = Arrays.asList(
                LeaseEpochFencingSupport.EdgeProgressEvent.builder()
                        .executionId(exec.getExecutionId())
                        .taskId(task.getTaskId())
                        .leaseId(claimed.getLeaseId())
                        .leaseEpoch(epoch)
                        .sourceEventId("src-prog-1")
                        .kind(LeaseEpochFencingSupport.KIND_PROGRESS)
                        .summary("Ran unit tests offline")
                        .build(),
                LeaseEpochFencingSupport.EdgeProgressEvent.builder()
                        .executionId(exec.getExecutionId())
                        .taskId(task.getTaskId())
                        .leaseId(claimed.getLeaseId())
                        .leaseEpoch(epoch)
                        .sourceEventId("src-ev-1")
                        .kind(LeaseEpochFencingSupport.KIND_EVIDENCE)
                        .summary("mvn test exit 0")
                        .detail("target/surefire-reports")
                        .build()
        );

        // First replay with clientProjectedSeq = 0 -> accepted and marked ACCEPTED_SYNCING because projection lags durable seq
        LeaseEpochFencingSupport.EdgeCatchupResult r1 = center.ingestOfflineEvents(
                "edge-offline", join.getCredentialToken(), batch, 0L);
        Assert.assertEquals(2, r1.getAcceptedCount());
        Assert.assertEquals(0, r1.getDeduplicatedCount());
        Assert.assertEquals(0, r1.getFencedCount());
        Assert.assertEquals(LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING, r1.getSyncState());

        // Second & third replays of the exact same batch across repeated reconnects
        LeaseEpochFencingSupport.EdgeCatchupResult r2 = center.ingestOfflineEvents(
                "edge-offline", join.getCredentialToken(), batch, r1.getDurableEventSeq());
        LeaseEpochFencingSupport.EdgeCatchupResult r3 = center.ingestOfflineEvents(
                "edge-offline", join.getCredentialToken(), batch, r1.getDurableEventSeq());

        Assert.assertEquals(0, r2.getAcceptedCount());
        Assert.assertEquals(2, r2.getDeduplicatedCount());
        Assert.assertEquals(LeaseEpochFencingSupport.SYNC_STATE_SYNCED, r2.getSyncState());
        Assert.assertEquals(0, r3.getAcceptedCount());
        Assert.assertEquals(2, r3.getDeduplicatedCount());

        // Strictly 1 progress event + 1 evidence event in ledger, and strictly 1 EvidenceRecord!
        List<HarnessEventRecord> syncedEvents = LeaseEpochFencingSupport.listSyncedExecutionEvents(gw, exec.getExecutionId());
        Assert.assertEquals(2, syncedEvents.size());
        int matchingEvidence = 0;
        for (EvidenceRecord ev : gw.getState().getEvidence().values()) {
            if (exec.getExecutionId().equals(ev.getExecutionId())) {
                matchingEvidence++;
            }
        }
        Assert.assertEquals("Replayed evidence must be stored strictly once", 1, matchingEvidence);
    }

    @Test
    public void concurrentDescriptionSpecEditsTriggerThreeWayConflictWithAuthorsAndDiffSummary() {
        Map<String, Object> basePayload = new LinkedHashMap<String, Object>();
        basePayload.put("taskId", "task-doc-1");
        basePayload.put("description", "Initial spec:\nStep 1: validate input");
        basePayload.put("updatedBy", "alice");

        Map<String, Object> localPayload = new LinkedHashMap<String, Object>(basePayload);
        localPayload.put("description", "Initial spec:\nStep 1: validate input\nStep 2: local cache");
        localPayload.put("updatedBy", "bob-laptop");

        Map<String, Object> remotePayload = new LinkedHashMap<String, Object>(basePayload);
        remotePayload.put("description", "Initial spec:\nStep 1: validate input\nStep 2: server lease fence");
        remotePayload.put("updatedBy", "carol-center");

        HarnessEntityRecord base = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-doc-1").entityVersion(1L)
                .status("ACTIVE").payloadJson(HarnessJson.toJson(basePayload)).build();
        HarnessEntityRecord local = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-doc-1").entityVersion(2L)
                .status("ACTIVE").payloadJson(HarnessJson.toJson(localPayload)).build();
        HarnessEntityRecord center = HarnessEntityRecord.builder()
                .entityType(EntityKind.TASK.name()).entityId("task-doc-1").entityVersion(2L)
                .status("ACTIVE").payloadJson(HarnessJson.toJson(remotePayload)).build();

        ThreeWayEntityMerger.MergeOutcome outcome = ThreeWayEntityMerger.merge(
                base, local, center, EdgeSyncConflictPolicy.DETECT_AND_REPORT);
        Assert.assertEquals(EdgeSyncResolution.Action.CONFLICT, outcome.getAction());
        Assert.assertEquals(1, outcome.getConflicts().size());

        EdgeSyncConflict conflict = outcome.getConflicts().get(0);
        Assert.assertEquals("description", conflict.getField());
        Assert.assertEquals("description", conflict.getFieldPath());
        Assert.assertTrue(conflict.isEditableField());
        Assert.assertEquals("Initial spec:\nStep 1: validate input", conflict.getBaseValue());
        Assert.assertEquals("Initial spec:\nStep 1: validate input\nStep 2: local cache", conflict.getLocalValue());
        Assert.assertEquals("Initial spec:\nStep 1: validate input\nStep 2: server lease fence", conflict.getRemoteValue());
        Assert.assertEquals("bob-laptop", conflict.getLocalAuthor());
        Assert.assertEquals("carol-center", conflict.getRemoteAuthor());
        Assert.assertNotNull(conflict.getDiffSummary());
        Assert.assertTrue(conflict.getDiffSummary().contains("description"));
        Assert.assertFalse(conflict.getDiffLines().isEmpty());
    }

    @Test
    public void fleetCenterEdgeSyncPreservesRealLocalAndRemoteAuthorsFromPayloads() throws Exception {
        HarnessCommandGateway gw = newGateway("w09_f3_authors");
        FleetCenterService center = new FleetCenterService(gw);
        HarnessActor owner = HarnessActor.owner("human:owner");
        gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-author-1").scopeKey("scope-a").title("Original Title").goal("Base goal").build(), owner);

        EdgeJoinResponse joined = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("edge-alice").displayName("Alice Generic Node").build());

        HarnessEntityRecord baseEntity = null;
        for (HarnessEntityRecord rec : joined.getCenterEntities()) {
            if ("TASK".equals(rec.getEntityType()) && "task-author-1".equals(rec.getEntityId())) {
                baseEntity = rec.copy();
                break;
            }
        }
        Assert.assertNotNull("Task entity must be seeded on edgeJoin", baseEntity);

        // Update center entity with real remote author metadata ("carol-reviewer") persisted on TaskRecord.metadata
        Map<String, Object> centerPayload = new LinkedHashMap<String, Object>(HarnessJson.parseMap(baseEntity.getPayloadJson()));
        centerPayload.put("title", "Center Edited Title");
        Map<String, Object> centerMeta = new LinkedHashMap<String, Object>();
        centerMeta.put("updatedBy", "carol-reviewer");
        centerPayload.put("metadata", centerMeta);
        HarnessEntityRecord centerUpdated = baseEntity.toBuilder()
                .entityVersion(baseEntity.getEntityVersion() + 1L)
                .payloadJson(HarnessJson.toJson(centerPayload))
                .build();
        gw.applySyncedEntity(centerUpdated, HarnessActor.owner("carol-reviewer"));

        // Local edge modifies the same field with real local author metadata ("alice-laptop") and omits request.localAuthor
        Map<String, Object> localPayload = new LinkedHashMap<String, Object>(HarnessJson.parseMap(baseEntity.getPayloadJson()));
        localPayload.put("title", "Local Edited Title");
        localPayload.put("updatedBy", "alice-laptop");
        HarnessEntityRecord localUpdated = baseEntity.toBuilder()
                .entityVersion(baseEntity.getEntityVersion() + 1L)
                .payloadJson(HarnessJson.toJson(localPayload))
                .build();

        EdgeSyncResponse syncResp = center.edgeSync(EdgeSyncRequest.builder()
                .nodeId("edge-alice")
                .credentialToken(joined.getCredentialToken())
                .writerEpoch(joined.getWriterEpoch())
                .baseSyncSeq(joined.getHeadEventSeq())
                .conflictPolicy(EdgeSyncConflictPolicy.DETECT_AND_REPORT)
                .baseEntities(Collections.singletonList(baseEntity))
                .localEntities(Collections.singletonList(localUpdated))
                .build());

        Assert.assertTrue("Concurrent title edit must report conflict", syncResp.isHasConflicts());
        EdgeSyncConflict titleConflict = null;
        for (EdgeSyncConflict c : syncResp.getConflicts()) {
            if ("title".equals(c.getField())) {
                titleConflict = c;
                break;
            }
        }
        Assert.assertNotNull("Expected title conflict", titleConflict);
        Assert.assertEquals("alice-laptop", titleConflict.getLocalAuthor());
        Assert.assertEquals("carol-reviewer", titleConflict.getRemoteAuthor());
        Assert.assertEquals("Local Edited Title", titleConflict.getLocalValue());
        Assert.assertEquals("Center Edited Title", titleConflict.getRemoteValue());
    }

    @Test
    public void httpFleetTransportReconstructsStructuredLeaseEpochFencedExceptionOn409() throws Exception {
        HarnessCommandGateway gw = newGateway("w09_f4_http_transport");
        FleetCenterService center = new FleetCenterService(gw);
        HttpFleetServer httpServer = new HttpFleetServer(center, "127.0.0.1", 0);
        httpServer.start();
        HttpFleetTransport transport = new HttpFleetTransport(httpServer.getBaseUrl());
        try {
            EdgeJoinResponse oldJoin = transport.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-old").displayName("Old Laptop").tags(Collections.singletonList("java")).build());
            EdgeJoinResponse newJoin = transport.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-new").displayName("Takeover Workstation").tags(Collections.singletonList("java")).build());

            HarnessActor owner = HarnessActor.owner("human:owner");
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-f4").scopeKey("scope-f4").title("F4 transport test")
                    .requiredTags(Collections.singletonList("java")).build(), owner);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-f4").taskId(task.getTaskId()).scopeKey("scope-f4")
                    .requiredTags(Collections.singletonList("java")).build());

            ExecutionRecord oldClaim = transport.claimExecution(ExecutionClaimRequest.builder()
                    .nodeId("edge-old").credentialToken(oldJoin.getCredentialToken())
                    .executionId(exec.getExecutionId()).workerId("worker-old").leaseDurationMillis(60_000L).build());
            long oldEpoch = oldClaim.getFencingToken();

            UnregisterNodeResult unreg = transport.unregisterNode(UnregisterNodeRequest.builder()
                    .nodeId("edge-old").force(true).reason("partition").actor(owner).build());
            ExecutionRecord newClaim = transport.takeoverOrphan(TakeoverOrphanRequest.builder()
                    .exportId(unreg.getOrphanExports().get(0).getExportId())
                    .targetNodeId("edge-new").credentialToken(newJoin.getCredentialToken())
                    .workerId("worker-new").leaseDurationMillis(60_000L).actor(owner).build());
            long newEpoch = newClaim.getFencingToken();
            Assert.assertTrue(newEpoch > oldEpoch);

            EdgeJoinResponse reJoin = transport.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-old").displayName("Old Laptop").tags(Collections.singletonList("java")).build());

            try {
                transport.persistOutcome(ExecutionOutcomeRequest.builder()
                        .nodeId("edge-old")
                        .credentialToken(reJoin.getCredentialToken())
                        .leaseEpoch(oldEpoch)
                        .sourceEventId("evt-f4-stale")
                        .outcome(HarnessExecutionOutcome.builder()
                                .executionId(exec.getExecutionId())
                                .leaseId(oldClaim.getLeaseId())
                                .fencingToken(oldEpoch)
                                .status(ExecutionStatus.SUCCEEDED)
                                .outputText("STALE_TRANSPORT_OUTCOME")
                                .build())
                        .build());
                Assert.fail("Expected LeaseEpochFencedException from HttpFleetTransport.persistOutcome");
            } catch (LeaseEpochFencingSupport.LeaseEpochFencedException ex) {
                Assert.assertEquals(409, ex.getHttpStatus());
                Assert.assertEquals(FleetCenterService.ERROR_EPOCH_FENCED, ex.getErrorCode());
                LeaseEpochFencingSupport.FencedWriteRecord rec = ex.getArchivedRecord();
                Assert.assertNotNull("Archived FencedWriteRecord must be reconstructed from 409 JSON", rec);
                Assert.assertNotNull(rec.getArchiveId());
                Assert.assertEquals(exec.getExecutionId(), rec.getExecutionId());
                Assert.assertEquals(task.getTaskId(), rec.getTaskId());
                Assert.assertEquals("edge-new", rec.getCurrentOwnerNodeId());
                Assert.assertEquals("worker-new", rec.getCurrentOwnerWorkerId());
                Assert.assertEquals(oldEpoch, rec.getStaleLeaseEpoch());
                Assert.assertEquals(newEpoch, rec.getCurrentLeaseEpoch());
                Assert.assertTrue(rec.isLocalWorkPreserved());
            }
        } finally {
            transport.close();
            httpServer.close();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
