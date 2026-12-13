package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.FrozenTaskContract;
import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.PresetHarnessContract;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunner;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies atomic {@link ContinuationPacketRecord} peer handoff/takeover with
 * {@code stewardshipEpoch} fencing AND creation-time {@link FrozenTaskContract}
 * immunity, {@code witnessRerunFrozenGates}, and {@code migrateTaskContract} on
 * both embedded SQLite and {@link FileHarnessStore}.
 */
public class PeerContinuationAndFrozenContractTest {

    @Test
    public void peerContinuationAndFrozenContractWorkOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-peer-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-peer", "h-peer");
            try {
                runPeerContinuationFlow(store);
                runFrozenContractAndMigrationFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void peerContinuationAndFrozenContractWorkOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-peer-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runPeerContinuationFlow(store);
                runFrozenContractAndMigrationFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runPeerContinuationFlow(HarnessStore store) {
        HarnessActor peerA = HarnessActor.agent("peer-alpha");
        HarnessActor peerB = HarnessActor.agent("peer-beta");
        HarnessActor human = HarnessActor.human("supervisor-bob");

        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), peerA);
        PeerContinuationService peerService = new PeerContinuationService(gateway);

        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("peer-scope")
                .title("Long-running migration")
                .build(), human);
        ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task.getTaskId())
                .scopeKey("peer-scope")
                .agentId(peerA.getId())
                .build(), peerA);
        exec = gateway.claimExecution(exec.getExecutionId(), "worker-alpha", 60_000L);
        long initialFencing = exec.getFencingToken();

        // 0. Non-steward peer MUST be rejected on both checkpoint() and handoff() before initial checkpoint (F-01)
        try {
            peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(0L)
                    .wipCommitSha("0000000")
                    .summary("Unauthorized peer checkpoint")
                    .build(), peerB);
            Assert.fail("Non-steward peer must be rejected on checkpoint()");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(0L)
                    .toActor(peerB)
                    .wipCommitSha("0000000")
                    .summary("Unauthorized peer handoff attempt")
                    .build(), peerB);
            Assert.fail("Non-steward peer must be rejected on handoff()");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }

        // 1. Checkpoint at epoch 0 -> 1
        ContinuationPacketRecord cp = peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                .executionId(exec.getExecutionId())
                .expectedStewardshipEpoch(0L)
                .branchName("feature/peer-wip")
                .baseCommitSha("1111111")
                .wipCommitSha("2222222")
                .bundlePath(".harness/bundles/wip-1.bundle")
                .receiptRefs(Collections.singletonList("rcpt_100"))
                .summary("Checkpointed WIP parser state")
                .build(), peerA);
        Assert.assertEquals(1L, cp.getStewardshipEpoch());
        Assert.assertEquals(ContinuationPacketRecord.Status.CHECKPOINTED, cp.getStatus());
        Assert.assertEquals("2222222", cp.getWipCommitSha());

        // 1b. Non-steward peer MUST be rejected after stewardship is established on peerA (F-01)
        try {
            peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(1L)
                    .wipCommitSha("2222223")
                    .summary("Unauthorized checkpoint after epoch 1")
                    .build(), peerB);
            Assert.fail("Non-steward peer must be rejected on checkpoint()");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(1L)
                    .toActor(peerB)
                    .wipCommitSha("2222223")
                    .summary("Unauthorized handoff after epoch 1")
                    .build(), peerB);
            Assert.fail("Non-steward peer must be rejected on handoff()");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }

        // 2. Stale expectedStewardshipEpoch MUST be fenced
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(0L)
                    .wipCommitSha("3333333")
                    .summary("Stale handoff attempt")
                    .build(), peerA);
            Assert.fail("Stale stewardshipEpoch must be rejected");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARDSHIP_EPOCH_FENCED, expected.getErrorCode());
        }

        // 3. Valid handoff advances stewardshipEpoch to 2 and carries worktree spec
        ContinuationPacketRecord.WorktreeMaterializationSpec wtSpec =
                ContinuationPacketRecord.WorktreeMaterializationSpec.builder()
                        .enabled(true)
                        .branchName("feature/peer-wip")
                        .baseCommitSha("1111111")
                        .wipCommitSha("3333333")
                        .sourceBundlePath(".harness/bundles/wip-2.bundle")
                        .targetWorktreePath(".worktrees/peer-beta-resume")
                        .build();
        ContinuationPacketRecord handoff = peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                .executionId(exec.getExecutionId())
                .expectedStewardshipEpoch(1L)
                .toActor(peerB)
                .toNodeId("node-beta")
                .wipCommitSha("3333333")
                .bundlePath(".harness/bundles/wip-2.bundle")
                .materializeWorktree(wtSpec)
                .receiptRefs(Arrays.asList("rcpt_100", "rcpt_101"))
                .summary("Handing off to peer-beta for verification")
                .build(), peerA);
        Assert.assertEquals(2L, handoff.getStewardshipEpoch());
        Assert.assertEquals(ContinuationPacketRecord.Status.HANDOFF_PENDING, handoff.getStatus());

        // 4. acceptHandoff transfers lease, bumps fencingToken, advances stewardshipEpoch to 3
        ContinuationPacketRecord accepted = peerService.acceptHandoff(
                PeerContinuationService.AcceptHandoffRequest.builder()
                        .packetId(handoff.getPacketId())
                        .expectedStewardshipEpoch(2L)
                        .workerId("worker-beta")
                        .targetNodeId("node-beta")
                        .leaseDurationMillis(90_000L)
                        .build(), peerB);
        Assert.assertEquals(3L, accepted.getStewardshipEpoch());
        Assert.assertEquals(ContinuationPacketRecord.Status.ACCEPTED, accepted.getStatus());
        Assert.assertEquals("worker-beta", accepted.getWorkerId());
        Assert.assertTrue("Fencing token must advance on lease transfer", accepted.getFencingToken() > initialFencing);
        Assert.assertNotNull(accepted.getMaterializeWorktree());
        Assert.assertTrue(accepted.getMaterializeWorktree().isEnabled());

        ExecutionRecord afterAccept = gateway.getExecution(exec.getExecutionId());
        Assert.assertEquals("worker-beta", afterAccept.getWorkerId());
        Assert.assertEquals(accepted.getLeaseId(), afterAccept.getLeaseId());
        Assert.assertEquals(accepted.getFencingToken(), afterAccept.getFencingToken());

        // 5. Double-accept MUST fail closed
        try {
            peerService.acceptHandoff(PeerContinuationService.AcceptHandoffRequest.builder()
                    .packetId(handoff.getPacketId())
                    .build(), peerB);
            Assert.fail("Double accept must be rejected");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_PACKET_NOT_PENDING, expected.getErrorCode());
        }

        // 5b. Zombie peerA (no longer steward after peerB accepted) MUST be rejected on checkpoint() & handoff() (F-01)
        try {
            peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(3L)
                    .wipCommitSha("4444444")
                    .summary("Zombie peerA checkpoint")
                    .build(), peerA);
            Assert.fail("Zombie peerA must be rejected on checkpoint() once peerB holds stewardship");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(3L)
                    .toActor(peerA)
                    .wipCommitSha("4444444")
                    .summary("Zombie peerA self-handoff bypass attempt")
                    .build(), peerA);
            Assert.fail("Zombie peerA must be rejected on handoff() to prevent bypassing forceTakeover()");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }

        // 6. forceTakeover rejects agents and unconfirmed humans
        try {
            peerService.forceTakeover(PeerContinuationService.ForceTakeoverRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(3L)
                    .humanConfirmed(true)
                    .reason("Agent trying takeover")
                    .build(), peerA);
            Assert.fail("Agent must never be allowed to forceTakeover");
        } catch (HarnessValidationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_HUMAN_CONFIRMATION_REQUIRED, expected.getErrorCode());
        }

        try {
            peerService.forceTakeover(PeerContinuationService.ForceTakeoverRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(3L)
                    .humanConfirmed(false)
                    .reason("Missing confirmation")
                    .build(), human);
            Assert.fail("Unconfirmed human forceTakeover must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_HUMAN_CONFIRMATION_REQUIRED, expected.getErrorCode());
        }

        // 7. Verified human forceTakeover succeeds and advances stewardshipEpoch to 4
        ContinuationPacketRecord takenOver = peerService.forceTakeover(
                PeerContinuationService.ForceTakeoverRequest.builder()
                        .executionId(exec.getExecutionId())
                        .expectedStewardshipEpoch(3L)
                        .humanConfirmed(true)
                        .newStewardActor(peerA)
                        .newWorkerId("worker-recovery")
                        .reason("node-beta lost power; emergency recovery")
                        .build(), human);
        Assert.assertEquals(4L, takenOver.getStewardshipEpoch());
        Assert.assertEquals(ContinuationPacketRecord.Status.TAKEN_OVER, takenOver.getStatus());
        Assert.assertEquals("worker-recovery", takenOver.getWorkerId());
        Assert.assertEquals(human.getId(), takenOver.getConfirmedByHuman().getId());
        Assert.assertTrue(takenOver.getFencingToken() > accepted.getFencingToken());

        // 8. After forceTakeover -> peerA is steward again; zombie peerB is rejected while peerA can checkpoint
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(exec.getExecutionId())
                    .expectedStewardshipEpoch(4L)
                    .wipCommitSha("5555555")
                    .summary("Zombie peerB handoff after forceTakeover")
                    .build(), peerB);
            Assert.fail("Former steward peerB must be rejected after human forceTakeover");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }
        ContinuationPacketRecord recoveredCp = peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                .executionId(exec.getExecutionId())
                .expectedStewardshipEpoch(4L)
                .wipCommitSha("5555556")
                .summary("New steward peerA checkpoint after recovery")
                .build(), peerA);
        Assert.assertEquals(4L, recoveredCp.getStewardshipEpoch());
        Assert.assertEquals(peerA.getId(), recoveredCp.getStewardActor().getId());

        // 9. Unclaimed execution (no steward/worker/agent yet): agent rejected, explicit human owner allowed
        TaskRecord unclaimedTask = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("peer-scope")
                .title("Unclaimed task for steward check")
                .build(), human);
        ExecutionRecord unclaimedExec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(unclaimedTask.getTaskId())
                .scopeKey("peer-scope")
                .build(), human);
        try {
            peerService.handoff(PeerContinuationService.HandoffRequest.builder()
                    .executionId(unclaimedExec.getExecutionId())
                    .expectedStewardshipEpoch(0L)
                    .wipCommitSha("6666666")
                    .summary("Unassigned agent handoff attempt")
                    .build(), peerB);
            Assert.fail("Unassigned agent must not hand off an unclaimed execution");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(PeerContinuationService.ERROR_STEWARD_OWNERSHIP_REQUIRED, expected.getErrorCode());
        }
        ContinuationPacketRecord humanInit = peerService.checkpoint(PeerContinuationService.CheckpointRequest.builder()
                .executionId(unclaimedExec.getExecutionId())
                .expectedStewardshipEpoch(0L)
                .wipCommitSha("6666667")
                .summary("Human owner initializes continuation")
                .build(), human);
        Assert.assertEquals(human.getId(), humanInit.getStewardActor().getId());
    }

    private void runFrozenContractAndMigrationFlow(HarnessStore store) {
        HarnessActor worker = HarnessActor.agent("agent-dev");
        HarnessActor reviewer = HarnessActor.agent("agent-reviewer");
        HarnessActor human = HarnessActor.human("owner-carol");

        // Preset v1: strict witness gate "gate-v1" + human content-pinned consent
        HarnessContract strictV1 = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(true)
                .requiredWitnessGate("gate-v1")
                .build();
        PresetHarnessContract contractV1 = PresetHarnessContract.builder()
                .preset("strict-preset", strictV1)
                .build();
        HarnessCommandGateway gwV1 = new HarnessCommandGateway(store, contractV1, worker);

        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put(HarnessContract.PRESET_METADATA_KEY, "strict-preset");
        TaskRecord task1 = gwV1.createTask(HarnessTaskSpec.builder()
                .scopeKey("frozen-scope")
                .title("Task pinned to v1")
                .metadata(meta)
                .build(), human);
        TaskRecord task2 = gwV1.createTask(HarnessTaskSpec.builder()
                .scopeKey("frozen-scope")
                .title("Task to migrate to v2")
                .metadata(meta)
                .build(), human);

        FrozenTaskContract frozen1 = gwV1.getFrozenTaskContract(task1.getTaskId());
        Assert.assertNotNull("FrozenTaskContract must be pinned on creation", frozen1);
        Assert.assertEquals("strict-preset", frozen1.getPresetKey());
        Assert.assertTrue(frozen1.isContentPinnedConsentRequired());
        Assert.assertTrue(frozen1.getRequiredWitnessGates().contains("gate-v1"));

        // Reopen gateway with EVOLVED preset definition: "strict-preset" relaxed (no consent, no witness gates!)
        HarnessContract relaxedV2 = HarnessContract.builder()
                .requiresApprovedReview(false)
                .requiresIndependentReview(false)
                .requiresContentPinnedConsent(false)
                .requiresCompletionEvidence(false)
                .build();
        PresetHarnessContract contractV2 = PresetHarnessContract.builder()
                .preset("strict-preset", relaxedV2)
                .preset("relaxed-v2", relaxedV2)
                .build();
        HarnessCommandGateway gwV2 = new HarnessCommandGateway(store, contractV2, worker);

        // Task 1 MUST remain immune to preset drift and still enforce frozen gate-v1 + review + consent!
        ExecutionRecord exec1 = gwV2.createExecution(HarnessExecutionSpec.builder()
                .taskId(task1.getTaskId())
                .scopeKey("frozen-scope")
                .build(), worker);
        exec1 = gwV2.claimExecution(exec1.getExecutionId(), "w-dev", 60_000L);
        io.github.lnyocly.ai4j.harness.EvidenceRecord ev1 = gwV2.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .scopeKey("frozen-scope")
                .kind("build_log")
                .location("target/build.log")
                .summary("Compiled cleanly")
                .build(), worker);
        gwV2.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(exec1.getExecutionId())
                .leaseId(exec1.getLeaseId())
                .fencingToken(exec1.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done 1")
                .build());
        SubmissionRecord sub1 = gwV2.submitTask(task1.getTaskId(), exec1.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Finished feature")
                        .evidenceIds(Collections.singletonList(ev1.getEvidenceId()))
                        .build(), worker);

        // Attempt to complete without frozen witness/review/consent MUST fail closed!
        try {
            gwV2.completeTask(task1.getTaskId(), sub1.getSubmissionId(), human);
            Assert.fail("Frozen contract must reject completion despite relaxed live preset");
        } catch (HarnessValidationException expected) {
            // Expected: frozen contract gates still enforced
        }

        // Satisfy frozen gates via witnessRerunFrozenGates + independent review + human consent
        List<GateRunRecord> witnessRuns = gwV2.witnessRerunFrozenGates(
                task1.getTaskId(), exec1.getExecutionId(), sub1.getSubmissionId(),
                new WitnessRunner() {
                    @Override
                    public WitnessResult run(WitnessRequest request) {
                        Assert.assertEquals("gate-v1", request.getGateName());
                        return WitnessResult.builder()
                                .exitCode(0)
                                .passed(true)
                                .output("gate-v1 ok")
                                .summary("Frozen witness gate-v1 verified")
                                .build();
                    }
                }, human);
        Assert.assertEquals(1, witnessRuns.size());
        Assert.assertTrue(witnessRuns.get(0).isPassed());

        gwV2.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .rationale("Looks good")
                .build(), reviewer);
        gwV2.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .approved(true)
                .rationale("Consent granted")
                .build(), human);

        gwV2.recordAcceptance(io.github.lnyocly.ai4j.harness.AcceptanceRecord.builder()
                .acceptanceId("acc_frozen_1")
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .submissionId(sub1.getSubmissionId())
                .checkId("frozen-acceptance")
                .status(io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus.PASS)
                .summary("Acceptance passed")
                .build(), reviewer);
        TaskRecord completed1 = gwV2.completeTask(task1.getTaskId(), sub1.getSubmissionId(), human);
        Assert.assertEquals(TaskStatus.DONE, completed1.getStatus());

        // Task 2: agent cannot migrate contract; human supervisor explicitly migrates to relaxed-v2
        try {
            gwV2.migrateTaskContract(task2.getTaskId(), "relaxed-v2", "Agent trying bypass", worker);
            Assert.fail("Agent must not be allowed to migrate frozen task contract");
        } catch (HarnessValidationException expected) {
            // Expected
        }

        TaskRecord migrated2 = gwV2.migrateTaskContract(
                task2.getTaskId(), "relaxed-v2", "Approved migration to relaxed-v2", human);
        Assert.assertNotNull(migrated2.getFrozenContract());
        Assert.assertEquals("relaxed-v2", migrated2.getFrozenContract().getPresetKey());
        Assert.assertEquals(1, migrated2.getFrozenContract().getMigrationCount());
        Assert.assertFalse(migrated2.getFrozenContract().isContentPinnedConsentRequired());
        Assert.assertTrue(migrated2.getFrozenContract().getRequiredWitnessGates().isEmpty());

        ExecutionRecord exec2 = gwV2.createExecution(HarnessExecutionSpec.builder()
                .taskId(task2.getTaskId())
                .scopeKey("frozen-scope")
                .build(), worker);
        exec2 = gwV2.claimExecution(exec2.getExecutionId(), "w-dev", 60_000L);
        gwV2.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(exec2.getExecutionId())
                .leaseId(exec2.getLeaseId())
                .fencingToken(exec2.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done 2")
                .build());
        SubmissionRecord sub2 = gwV2.submitTask(task2.getTaskId(), exec2.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Finished after migration")
                        .build(), worker);
        TaskRecord completed2 = gwV2.completeTask(task2.getTaskId(), sub2.getSubmissionId(), human);
        Assert.assertEquals(TaskStatus.DONE, completed2.getStatus());
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }
}
