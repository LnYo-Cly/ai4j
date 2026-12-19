package io.github.lnyocly.ai4j.harness;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic negative-control tests for witness gate digest pinning,
 * fail-closed legacy lookup, Worker self-review exclusion, coverage admission,
 * and structured gate violations.
 */
public class WitnessGateBindingAndCoverageTest {

    private Path directory;

    @Before
    public void setUp() throws Exception {
        directory = Files.createTempDirectory("ai4j-witness-binding-");
    }

    @After
    public void tearDown() throws Exception {
        if (directory != null && Files.exists(directory)) {
            Files.walk(directory)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                            // Best effort cleanup
                        }
                    });
        }
    }

    private HarnessCommandGateway gateway(String name, HarnessContract contract) {
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(directory.resolve(name))
                .harnessId(name)
                .build());
        return new HarnessCommandGateway(store, contract, HarnessActor.agent("coder-agent"));
    }

    private static HarnessContract.Builder witnessContract() {
        return HarnessContract.builder()
                .requiredWitnessGate("verify")
                .requiresApprovedReview(false)
                .requiresIndependentReview(false)
                .requiresCompletionEvidence(false);
    }

    private static WitnessRunner passingRunner() {
        return new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(0)
                        .passed(true)
                        .output("ok")
                        .summary("verify passed")
                        .build();
            }
        };
    }

    private static SubmissionRecord submitSimple(HarnessCommandGateway gw,
                                                 HarnessActor agent,
                                                 String taskId,
                                                 String executionId) {
        gw.createTask(HarnessTaskSpec.builder()
                .taskId(taskId)
                .scopeKey("scope-witness")
                .title("Witness binding task")
                .build(), agent);
        gw.createExecution(HarnessExecutionSpec.builder()
                .executionId(executionId)
                .taskId(taskId)
                .scopeKey("scope-witness")
                .build(), agent);
        ExecutionRecord claimed = gw.claimExecution(executionId, "worker-1", 60_000L);
        gw.recordEvidence(HarnessEvidenceSpec.builder()
                .evidenceId("ev-" + taskId)
                .scopeKey("scope-witness")
                .taskId(taskId)
                .executionId(executionId)
                .kind("log")
                .location("ci")
                .summary("build log")
                .build(), agent);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        return gw.submitTask(taskId, executionId, HarnessSubmissionSpec.builder()
                .completionClaim("done")
                .evidenceIds(Collections.singletonList("ev-" + taskId))
                .build(), agent);
    }

    private static EvidenceRecord evidenceFor(String evidenceId, TaskRecord task, SubmissionRecord submission) {
        return EvidenceRecord.builder()
                .evidenceId(evidenceId)
                .scopeKey(task.getScopeKey())
                .taskId(task.getTaskId())
                .executionId(submission.getExecutionId())
                .kind("witness-gate-run")
                .location("verify")
                .summary("witness pass")
                .createdAtEpochMs(1L)
                .build();
    }

    private static GateRunRecord boundRun(String gateRunId,
                                          TaskRecord task,
                                          SubmissionRecord submission,
                                          String gateName,
                                          String submissionDigest,
                                          String contractDigest,
                                          CoverageScope scope,
                                          String evidenceId,
                                          String... modules) {
        return GateRunRecord.builder()
                .gateRunId(gateRunId)
                .taskId(task.getTaskId())
                .executionId(submission.getExecutionId())
                .submissionId(submission.getSubmissionId())
                .submissionDigest(submissionDigest)
                .contractDigest(contractDigest)
                .coverageScope(scope)
                .coveredModules(Arrays.asList(modules))
                .gateName(gateName)
                .command("verify")
                .exitCode(0)
                .passed(true)
                .digest("digest-" + gateRunId)
                .evidenceId(evidenceId)
                .summary("passed")
                .createdAtEpochMs(10L)
                .build();
    }

    private static GateRunRecord currentBoundRun(String gateRunId,
                                                 TaskRecord task,
                                                 SubmissionRecord submission,
                                                 CoverageScope scope,
                                                 String... modules) {
        return boundRun(gateRunId, task, submission, "verify",
                HarnessDigests.computeSubmissionDigest(submission),
                WitnessGatePolicy.currentContractDigest(task),
                scope, "ev-shared", modules);
    }

    private static HarnessState stateFor(TaskRecord task,
                                         SubmissionRecord submission,
                                         GateRunRecord... runs) {
        HarnessState state = HarnessState.empty("witness-test-harness");
        state.getTasks().put(task.getTaskId(), task.copy());
        state.getSubmissions().put(submission.getSubmissionId(), submission.copy());
        state.getEvidence().put("ev-shared", evidenceFor("ev-shared", task, submission));
        for (GateRunRecord run : runs) {
            state.getGateRuns().put(run.getGateRunId(), run.copy());
        }
        return state;
    }

    private static void assertGateUnsatisfied(String expectedMessageFragment, Runnable action) {
        try {
            action.run();
            Assert.fail("expected GATE_UNSATISFIED but validation passed");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, expected.getErrorCode());
            if (expectedMessageFragment != null) {
                Assert.assertTrue("unexpected message: " + expected.getMessage(),
                        expected.getMessage().contains(expectedMessageFragment));
            }
        }
    }

    @Test
    public void staleSubmissionDigestRunIsRejectedWithGateUnsatisfied() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("stale-submission", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-1");
            HarnessActor owner = HarnessActor.owner("owner-1");
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-stale-1")
                    .scopeKey("scope-witness")
                    .title("Stale submission witness")
                    .build(), agent);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-stale-1")
                    .taskId("task-stale-1")
                    .scopeKey("scope-witness")
                    .build(), agent);
            ExecutionRecord claimed = gw.claimExecution("exec-stale-1", "worker-1", 60_000L);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-stale")
                    .scopeKey("scope-witness")
                    .taskId("task-stale-1")
                    .executionId("exec-stale-1")
                    .kind("log")
                    .location("ci")
                    .summary("build log")
                    .build(), agent);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub1 = gw.submitTask("task-stale-1", "exec-stale-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("first submission")
                            .evidenceIds(Collections.singletonList("ev-stale"))
                            .build(), agent);
            GateRunRecord green = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-stale-1")
                    .executionId("exec-stale-1")
                    .submissionId(sub1.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertEquals(HarnessDigests.computeSubmissionDigest(sub1), green.getSubmissionDigest());
            Assert.assertNull(green.getContractDigest());

            gw.reviewSubmission(sub1.getSubmissionId(), ReviewVerdict.CHANGES_REQUESTED,
                    "rework", "needs new submission", owner);
            SubmissionRecord sub2 = gw.submitTask("task-stale-1", "exec-stale-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("second submission")
                            .evidenceIds(Collections.singletonList("ev-stale"))
                            .build(), agent);
            Assert.assertNotEquals(sub1.getSubmissionDigest(), sub2.getSubmissionDigest());

            // Old green run pinned to sub1 must never satisfy sub2.
            try {
                gw.completeTask("task-stale-1", sub2.getSubmissionId(), owner);
                Assert.fail("stale green witness run must not satisfy a new submission");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, expected.getErrorCode());
            }

            // Same submissionId but stale submissionDigest must also be rejected.
            TaskRecord taskNow = gw.getTask("task-stale-1");
            GateRunRecord mismatchedDigest = boundRun("gr-stale-digest", taskNow, sub2, "verify",
                    sub1.getSubmissionDigest(), WitnessGatePolicy.currentContractDigest(taskNow),
                    null, "ev-shared");
            HarnessState state = stateFor(taskNow, sub2, mismatchedDigest);
            GovernanceReviewService service = new GovernanceReviewService(null, contract, null, null, owner);
            assertGateUnsatisfied("submissionDigest",
                    () -> service.validateCompletionGovernance(state, taskNow, sub2));
        } finally {
            gw.close();
        }
    }

    @Test
    public void migratedContractDigestRejectsStaleGreenRun() {
        HarnessContract presetA = witnessContract().build();
        HarnessContract presetB = witnessContract().build();
        PresetHarnessContract contract = PresetHarnessContract.builder()
                .preset("preset-a", presetA)
                .preset("preset-b", presetB)
                .build();
        HarnessCommandGateway gw = gateway("contract-migration", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-mig");
            HarnessActor owner = HarnessActor.owner("owner-mig");
            Map<String, Object> metadata = new LinkedHashMap<String, Object>();
            metadata.put(HarnessContract.PRESET_METADATA_KEY, "preset-a");
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-mig-1")
                    .scopeKey("scope-witness")
                    .title("Contract migration witness")
                    .metadata(metadata)
                    .build(), agent);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-mig-1")
                    .taskId("task-mig-1")
                    .scopeKey("scope-witness")
                    .build(), agent);
            ExecutionRecord claimed = gw.claimExecution("exec-mig-1", "worker-1", 60_000L);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-mig")
                    .scopeKey("scope-witness")
                    .taskId("task-mig-1")
                    .executionId("exec-mig-1")
                    .kind("log")
                    .location("ci")
                    .summary("build log")
                    .build(), agent);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = gw.submitTask("task-mig-1", "exec-mig-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("done")
                            .evidenceIds(Collections.singletonList("ev-mig"))
                            .build(), agent);
            FrozenTaskContract frozenA = gw.getTask("task-mig-1").getFrozenContract();
            Assert.assertNotNull(frozenA);
            GateRunRecord green = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-mig-1")
                    .executionId("exec-mig-1")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertEquals(frozenA.getContractDigest(), green.getContractDigest());

            TaskRecord migrated = gw.migrateTaskContract("task-mig-1", "preset-b",
                    "contract migration for negative control", owner);
            Assert.assertNotNull(migrated.getFrozenContract());
            Assert.assertNotEquals(frozenA.getContractDigest(),
                    migrated.getFrozenContract().getContractDigest());

            try {
                gw.completeTask("task-mig-1", sub.getSubmissionId(), owner);
                Assert.fail("stale green witness run must not satisfy a migrated contract");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, expected.getErrorCode());
                Assert.assertTrue("unexpected message: " + expected.getMessage(),
                        expected.getMessage().contains("contractDigest"));
            }
        } finally {
            gw.close();
        }
    }

    @Test
    public void taskOnlyLegacyGateRunIsRejectedByDefaultAndAllowedOnlyWithOptIn() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("legacy-task-only", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-legacy");
            HarnessActor owner = HarnessActor.owner("owner-legacy");
            SubmissionRecord sub = submitSimple(gw, agent, "task-legacy-1", "exec-legacy-1");
            TaskRecord task = gw.getTask("task-legacy-1");

            GateRunRecord legacy = GateRunRecord.builder()
                    .gateRunId("gr-legacy-task-only")
                    .taskId(task.getTaskId())
                    .gateName("verify")
                    .command("verify")
                    .exitCode(0)
                    .passed(true)
                    .digest("legacy-digest")
                    .evidenceId("ev-shared")
                    .summary("legacy task-level pass")
                    .createdAtEpochMs(5L)
                    .build();
            HarnessState state = stateFor(task, sub, legacy);

            Assert.assertNull(GovernanceReviewService.latestGateRun(state,
                    task.getTaskId(), sub.getExecutionId(), sub.getSubmissionId(), "verify"));
            Assert.assertNotNull(GovernanceReviewService.latestGateRun(state,
                    task.getTaskId(), sub.getExecutionId(), sub.getSubmissionId(), "verify", true));

            GovernanceReviewService service = new GovernanceReviewService(null, contract, null, null, owner);
            assertGateUnsatisfied("missing",
                    () -> service.validateCompletionGovernance(state, task, sub));

            HarnessContract optIn = witnessContract().allowLegacyGateRunFallback(true).build();
            GovernanceReviewService optInService = new GovernanceReviewService(null, optIn, null, null, owner);
            optInService.validateCompletionGovernance(state, task, sub);
        } finally {
            gw.close();
        }
    }

    @Test
    public void legacyCallerWithoutSubmissionIdImplicitlyBindsCurrentSubmission() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("legacy-implicit-binding", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-implicit");
            HarnessActor owner = HarnessActor.owner("owner-implicit");
            SubmissionRecord sub = submitSimple(gw, agent, "task-implicit-1", "exec-implicit-1");
            TaskRecord task = gw.getTask("task-implicit-1");
            String frozenDigest = WitnessGatePolicy.currentContractDigest(task);
            String expectedSubmissionDigest = HarnessDigests.computeSubmissionDigest(sub);

            // Legacy caller supplies only taskId/executionId; the kernel binds the current submission and digests.
            final AtomicReference<WitnessRequest> captured = new AtomicReference<WitnessRequest>();
            GateRunRecord implicitRun = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-implicit-1")
                    .executionId("exec-implicit-1")
                    .gateName("verify")
                    .command("verify")
                    .build(), req -> {
                        captured.set(req);
                        return WitnessResult.builder()
                                .exitCode(0).passed(true).output("ok").summary("verify passed").build();
                    }, HarnessActor.system("ci-witness"));
            Assert.assertEquals(sub.getSubmissionId(), implicitRun.getSubmissionId());
            Assert.assertEquals(expectedSubmissionDigest, implicitRun.getSubmissionDigest());
            Assert.assertEquals(frozenDigest, implicitRun.getContractDigest());
            Assert.assertNotNull(captured.get());
            Assert.assertEquals(sub.getSubmissionId(), captured.get().getSubmissionId());
            Assert.assertEquals(expectedSubmissionDigest, captured.get().getSubmissionDigest());
            Assert.assertEquals(frozenDigest, captured.get().getContractDigest());

            // A taskId-only legacy caller resolves the same current submission.
            GateRunRecord taskOnlyCaller = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-implicit-1")
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertEquals(sub.getSubmissionId(), taskOnlyCaller.getSubmissionId());
            Assert.assertEquals(expectedSubmissionDigest, taskOnlyCaller.getSubmissionDigest());
            Assert.assertEquals(frozenDigest, taskOnlyCaller.getContractDigest());

            Assert.assertEquals(TaskStatus.DONE,
                    gw.completeTask("task-implicit-1", sub.getSubmissionId(), owner).getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void legacyCallerImplicitBindingRejectsStaleExplicitIdAndTaskOnlyRecords() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("legacy-implicit-resubmit", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-implicit-2");
            HarnessActor owner = HarnessActor.owner("owner-implicit-2");
            SubmissionRecord sub1 = submitSimple(gw, agent, "task-implicit-2", "exec-implicit-2");
            gw.reviewSubmission(sub1.getSubmissionId(), ReviewVerdict.CHANGES_REQUESTED,
                    "rework", "needs new submission", owner);
            SubmissionRecord sub2 = gw.submitTask("task-implicit-2", "exec-implicit-2",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("second submission")
                            .evidenceIds(Collections.singletonList("ev-task-implicit-2"))
                            .build(), agent);
            TaskRecord task = gw.getTask("task-implicit-2");

            // Old task-only green record (no submissionId) remains unselectable and cannot satisfy completion.
            GateRunRecord legacyTaskOnly = GateRunRecord.builder()
                    .gateRunId("gr-legacy-task-only-implicit")
                    .taskId(task.getTaskId())
                    .gateName("verify")
                    .command("verify")
                    .exitCode(0)
                    .passed(true)
                    .digest("legacy-digest")
                    .evidenceId("ev-shared")
                    .summary("legacy task-level pass")
                    .createdAtEpochMs(5L)
                    .build();
            HarnessState legacyState = stateFor(task, sub2, legacyTaskOnly);
            Assert.assertNull(GovernanceReviewService.latestGateRun(legacyState,
                    task.getTaskId(), sub2.getExecutionId(), sub2.getSubmissionId(), "verify"));
            GovernanceReviewService service = new GovernanceReviewService(null, contract, null, null, owner);
            assertGateUnsatisfied("missing",
                    () -> service.validateCompletionGovernance(legacyState, task, sub2));

            // Explicit stale submissionId is rejected before the runner executes.
            final AtomicBoolean invoked = new AtomicBoolean(false);
            try {
                gw.witnessRerun(WitnessRunSpec.builder()
                        .taskId(task.getTaskId())
                        .executionId("exec-implicit-2")
                        .submissionId(sub1.getSubmissionId())
                        .gateName("verify")
                        .command("verify")
                        .build(), req -> {
                            invoked.set(true);
                            return WitnessResult.builder().exitCode(0).passed(true).summary("ok").build();
                        }, HarnessActor.system("ci-witness"));
                Assert.fail("explicit stale submissionId must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                        expected.getErrorCode());
            }
            Assert.assertFalse("stale explicit submission must be rejected before running the witness command",
                    invoked.get());

            // Explicit current submission with a stale digest is also rejected before the runner executes.
            try {
                gw.witnessRerun(WitnessRunSpec.builder()
                        .taskId(task.getTaskId())
                        .executionId("exec-implicit-2")
                        .submissionId(sub2.getSubmissionId())
                        .submissionDigest(sub1.getSubmissionDigest())
                        .gateName("verify")
                        .command("verify")
                        .build(), req -> {
                            invoked.set(true);
                            return WitnessResult.builder().exitCode(0).passed(true).summary("ok").build();
                        }, HarnessActor.system("ci-witness"));
                Assert.fail("stale explicit submissionDigest must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                        expected.getErrorCode());
            }
            Assert.assertFalse(invoked.get());

            // Legacy caller omitting submissionId binds the new current submission, not the superseded one.
            GateRunRecord implicitRun = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId(task.getTaskId())
                    .executionId("exec-implicit-2")
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertEquals(sub2.getSubmissionId(), implicitRun.getSubmissionId());
            Assert.assertEquals(HarnessDigests.computeSubmissionDigest(sub2), implicitRun.getSubmissionDigest());
            Assert.assertNotEquals(sub1.getSubmissionId(), implicitRun.getSubmissionId());

            // The old task-only record is still not selected after the new implicit binding exists.
            Assert.assertNull(GovernanceReviewService.latestGateRun(stateFor(task, sub2, legacyTaskOnly),
                    task.getTaskId(), sub2.getExecutionId(), sub2.getSubmissionId(), "verify"));

            Assert.assertEquals(TaskStatus.DONE,
                    gw.completeTask(task.getTaskId(), sub2.getSubmissionId(), owner).getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void workerSelfWitnessIsForbiddenWhileIndependentPrincipalsPass() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("worker-sod", contract);
        try {
            HarnessActor submitter = HarnessActor.agent("submitter-x");
            HarnessActor owner = HarnessActor.owner("owner-sod");
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-sod-1")
                    .scopeKey("scope-witness")
                    .title("Worker independence")
                    .build(), submitter);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sod-1")
                    .taskId("task-sod-1")
                    .scopeKey("scope-witness")
                    .agentId("exec-owner")
                    .build(), submitter);
            ExecutionRecord claimed = gw.claimExecution("exec-sod-1", "lease-worker", 60_000L);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-sod")
                    .scopeKey("scope-witness")
                    .taskId("task-sod-1")
                    .executionId("exec-sod-1")
                    .kind("log")
                    .location("ci")
                    .summary("build log")
                    .build(), submitter);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = gw.submitTask("task-sod-1", "exec-sod-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("done")
                            .evidenceIds(Collections.singletonList("ev-sod"))
                            .build(), submitter);

            final AtomicBoolean runnerInvoked = new AtomicBoolean(false);
            WitnessRunner trackingRunner = new WitnessRunner() {
                @Override
                public WitnessResult run(WitnessRequest request) {
                    runnerInvoked.set(true);
                    return WitnessResult.builder().exitCode(0).passed(true).summary("ok").build();
                }
            };
            List<HarnessActor> selfWorkers = Arrays.asList(
                    HarnessActor.worker("submitter-x"),
                    HarnessActor.worker("exec-owner"),
                    HarnessActor.worker("lease-worker"));
            for (HarnessActor selfWorker : selfWorkers) {
                try {
                    gw.witnessRerun(WitnessRunSpec.builder()
                            .taskId("task-sod-1")
                            .executionId("exec-sod-1")
                            .submissionId(sub.getSubmissionId())
                            .gateName("verify")
                            .command("verify")
                            .build(), trackingRunner, selfWorker);
                    Assert.fail("worker self-witness must be rejected for " + selfWorker.getId());
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                            expected.getErrorCode());
                }
            }
            Assert.assertFalse("self-witness must be rejected before running the witness command",
                    runnerInvoked.get());

            GateRunRecord independent = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-sod-1")
                    .executionId("exec-sod-1")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.worker("independent-witness"));
            Assert.assertTrue(independent.isPassed());
            GateRunRecord systemRun = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-sod-1")
                    .executionId("exec-sod-1")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("system-witness"));
            Assert.assertTrue(systemRun.isPassed());
            GateRunRecord humanRun = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-sod-1")
                    .executionId("exec-sod-1")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.human("human-witness"));
            Assert.assertTrue(humanRun.isPassed());

            try {
                gw.witnessRerun(WitnessRunSpec.builder()
                        .taskId("task-sod-1")
                        .executionId("exec-sod-1")
                        .submissionId(sub.getSubmissionId())
                        .gateName("verify")
                        .command("verify")
                        .build(), passingRunner(), HarnessActor.agent("agent-witness"));
                Assert.fail("AGENT actor must remain rejected on witnessRerun");
            } catch (HarnessValidationException expected) {
                Assert.assertNotNull(expected.getMessage());
            }

            // Completion still succeeds with independent witness runs present.
            TaskRecord done = gw.completeTask("task-sod-1", sub.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void partialCoverageAdmissionRequiresAffectedModulesAndNoGlobalTrigger() {
        HarnessContract base = witnessContract().build();
        HarnessCommandGateway gw = gateway("coverage-pure", base);
        try {
            HarnessActor agent = HarnessActor.agent("agent-cov");
            HarnessActor owner = HarnessActor.owner("owner-cov");
            SubmissionRecord sub = submitSimple(gw, agent, "task-cov-1", "exec-cov-1");
            TaskRecord task = gw.getTask("task-cov-1");

            HarnessContract partialContract = witnessContract()
                    .affectedModule("mod-a")
                    .affectedModule("mod-b")
                    .globalCoverageTrigger("shared-contract")
                    .build();
            GovernanceReviewService partialService = new GovernanceReviewService(null, partialContract,
                    null, null, owner);

            GateRunRecord covered = currentBoundRun("gr-covered", task, sub,
                    CoverageScope.PARTIAL, "mod-a", "mod-b");
            partialService.validateCompletionGovernance(stateFor(task, sub, covered), task, sub);

            GateRunRecord missingModule = currentBoundRun("gr-missing", task, sub,
                    CoverageScope.PARTIAL, "mod-a");
            assertGateUnsatisfied("missing affected modules",
                    () -> partialService.validateCompletionGovernance(stateFor(task, sub, missingModule), task, sub));

            HarnessContract triggerContract = witnessContract()
                    .affectedModule("mod-a")
                    .affectedModule("shared-contract")
                    .globalCoverageTrigger("shared-contract")
                    .build();
            GovernanceReviewService triggerService = new GovernanceReviewService(null, triggerContract,
                    null, null, owner);
            GateRunRecord triggerHit = currentBoundRun("gr-trigger", task, sub,
                    CoverageScope.PARTIAL, "mod-a", "shared-contract");
            assertGateUnsatisfied("global coverage trigger",
                    () -> triggerService.validateCompletionGovernance(stateFor(task, sub, triggerHit), task, sub));

            HarnessContract fullRequired = witnessContract()
                    .affectedModule("mod-a")
                    .requireFullCoverage(true)
                    .build();
            GovernanceReviewService fullService = new GovernanceReviewService(null, fullRequired,
                    null, null, owner);
            GateRunRecord partialButFullRequired = currentBoundRun("gr-full-required", task, sub,
                    CoverageScope.PARTIAL, "mod-a");
            assertGateUnsatisfied("requires full coverage",
                    () -> fullService.validateCompletionGovernance(stateFor(task, sub, partialButFullRequired),
                            task, sub));

            GateRunRecord fullRun = currentBoundRun("gr-full", task, sub, CoverageScope.FULL);
            partialService.validateCompletionGovernance(stateFor(task, sub, fullRun), task, sub);
        } finally {
            gw.close();
        }
    }

    @Test
    public void witnessRerunRecordsCoverageScopeAndPartialGateAdmitsCoveredModules() {
        HarnessContract contract = witnessContract()
                .affectedModule("mod-a")
                .affectedModule("mod-b")
                .globalCoverageTrigger("shared-contract")
                .build();
        HarnessCommandGateway gw = gateway("coverage-gateway", contract);
        try {
            HarnessActor agent = HarnessActor.agent("agent-cov-gw");
            HarnessActor owner = HarnessActor.owner("owner-cov-gw");
            SubmissionRecord sub = submitSimple(gw, agent, "task-cov-gw", "exec-cov-gw");
            GateRunRecord run = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-cov-gw")
                    .executionId("exec-cov-gw")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .specDigest("spec-digest-1")
                    .coverageScope(CoverageScope.PARTIAL)
                    .coveredModules(Arrays.asList("mod-a", "mod-b", "mod-a"))
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertEquals(CoverageScope.PARTIAL, run.getCoverageScope());
            Assert.assertEquals(Arrays.asList("mod-a", "mod-b"), run.getCoveredModules());
            Assert.assertEquals("spec-digest-1", run.getSpecDigest());
            Assert.assertEquals(HarnessDigests.computeSubmissionDigest(sub), run.getSubmissionDigest());

            GateRunRecord copy = run.copy();
            Assert.assertEquals(CoverageScope.PARTIAL, copy.getCoverageScope());
            Assert.assertEquals(Arrays.asList("mod-a", "mod-b"), copy.getCoveredModules());
            Assert.assertEquals("spec-digest-1", copy.getSpecDigest());

            TaskRecord done = gw.completeTask("task-cov-gw", sub.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void artifactContractGateEmitsStructuredViolationsAndKeepsReasonText() {
        ArtifactContract contract = ArtifactContract.builder()
                .source("tickets", "in/tickets.csv")
                .artifact(ArtifactContract.ArtifactSpec.builder("handover", "out/handover.csv")
                        .requiredFields("ticket_id", "action", "reason")
                        .allowedFields("ticket_id", "action", "reason")
                        .identifierField("ticket_id", "tickets")
                        .controlledVocabulary("action", "escalate", "hold")
                        .build())
                .build();
        final Map<String, String> files = new HashMap<String, String>();
        files.put("in/tickets.csv", "ticket_id,tier\nTK-1,vip\n");
        files.put("out/handover.csv", "ticket_id,action\nTK-1,refunded\n");
        ArtifactContractGate gate = new ArtifactContractGate("fidelity", contract, new ArtifactReader() {
            @Override
            public String read(String location) {
                return files.get(location);
            }
        });
        GateResult result = gate.evaluate(null, null, null);
        Assert.assertFalse(result.isPassed());
        Assert.assertTrue(result.getReason().contains("missing required field 'reason'"));
        Assert.assertTrue(result.getReason().contains("outside declared vocabulary"));
        Assert.assertFalse(result.getViolations().isEmpty());

        boolean foundMissingField = false;
        boolean foundVocabulary = false;
        for (GateViolation violation : result.getViolations()) {
            Assert.assertNotNull(violation.getCode());
            Assert.assertNotNull(violation.getTarget());
            Assert.assertNotNull(violation.getExpected());
            Assert.assertNotNull(violation.getActual());
            Assert.assertNotNull(violation.getRemediationHint());
            if ("MISSING_REQUIRED_FIELD".equals(violation.getCode())
                    && "handover.reason".equals(violation.getTarget())) {
                foundMissingField = true;
            }
            if ("VOCABULARY_VIOLATION".equals(violation.getCode())
                    && "handover.action".equals(violation.getTarget())) {
                foundVocabulary = true;
            }
        }
        Assert.assertTrue(foundMissingField);
        Assert.assertTrue(foundVocabulary);

        List<GateViolation> unresolved = GateResult.collectUnresolvedViolations(
                Collections.singletonList(result));
        Assert.assertEquals(result.getViolations().size(), unresolved.size());
        try {
            unresolved.add(GateViolation.builder().code("X").build());
            Assert.fail("collectUnresolvedViolations must be read-only");
        } catch (UnsupportedOperationException expected) {
            // expected read-only view
        }

        GateResult legacyFailure = GateResult.fail("legacy-gate", "legacy reason");
        Assert.assertEquals(1, legacyFailure.unresolvedViolations().size());
        Assert.assertEquals("GATE_FAILED", legacyFailure.unresolvedViolations().get(0).getCode());
        Assert.assertTrue(GateResult.pass("ok").unresolvedViolations().isEmpty());

        GateResult roundTripped = HarnessJson.copy(result, GateResult.class);
        Assert.assertEquals(result.getViolations().size(), roundTripped.getViolations().size());
        Assert.assertEquals(result.getReason(), roundTripped.getReason());

        GateResult legacyPayload = HarnessJson.fromJson(
                "{\"name\":\"legacy-gate\",\"status\":\"FAIL\",\"reason\":\"legacy failure\"}", GateResult.class);
        Assert.assertNotNull(legacyPayload.getViolations());
        Assert.assertTrue(legacyPayload.getViolations().isEmpty());
        Assert.assertEquals(1, legacyPayload.unresolvedViolations().size());
    }

    @Test
    public void workerSelfWitnessCannotBypassIndependenceWithAnotherExecutionId() {
        HarnessContract contract = witnessContract().build();
        HarnessCommandGateway gw = gateway("worker-sod-bypass", contract);
        try {
            HarnessActor submitter = HarnessActor.agent("submitter-bypass");
            HarnessActor owner = HarnessActor.owner("owner-bypass");
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-sod-bypass")
                    .scopeKey("scope-witness")
                    .title("Worker independence bypass")
                    .build(), submitter);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sod-bypass-main")
                    .taskId("task-sod-bypass")
                    .scopeKey("scope-witness")
                    .agentId("exec-owner-bypass")
                    .build(), submitter);
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-sod-bypass-alias")
                    .scopeKey("scope-witness")
                    .title("Scope-compatible alias task")
                    .build(), submitter);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sod-bypass-alias")
                    .taskId("task-sod-bypass-alias")
                    .scopeKey("scope-witness")
                    .build(), submitter);
            ExecutionRecord claimed = gw.claimExecution("exec-sod-bypass-main", "lease-worker-bypass", 60_000L);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-sod-bypass")
                    .scopeKey("scope-witness")
                    .taskId("task-sod-bypass")
                    .executionId("exec-sod-bypass-main")
                    .kind("log")
                    .location("ci")
                    .summary("build log")
                    .build(), submitter);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = gw.submitTask("task-sod-bypass", "exec-sod-bypass-main",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("done")
                            .evidenceIds(Collections.singletonList("ev-sod-bypass"))
                            .build(), submitter);

            List<HarnessActor> selfWorkers = Arrays.asList(
                    HarnessActor.worker("submitter-bypass"),
                    HarnessActor.worker("exec-owner-bypass"),
                    HarnessActor.worker("lease-worker-bypass"));
            for (HarnessActor selfWorker : selfWorkers) {
                try {
                    WitnessGatePolicy.assertIndependentWitnessPrecheck(gw.incrementalStore(),
                            sub.getSubmissionId(), "exec-sod-bypass-alias", selfWorker);
                    Assert.fail("precheck must reject self witness via alias executionId for "
                            + selfWorker.getId());
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                            expected.getErrorCode());
                }
            }

            final AtomicBoolean runnerInvoked = new AtomicBoolean(false);
            WitnessRunner trackingRunner = new WitnessRunner() {
                @Override
                public WitnessResult run(WitnessRequest request) {
                    runnerInvoked.set(true);
                    return WitnessResult.builder().exitCode(0).passed(true).summary("ok").build();
                }
            };
            for (HarnessActor selfWorker : selfWorkers) {
                try {
                    gw.witnessRerun(WitnessRunSpec.builder()
                            .taskId("task-sod-bypass")
                            .executionId("exec-sod-bypass-alias")
                            .submissionId(sub.getSubmissionId())
                            .gateName("verify")
                            .command("verify")
                            .build(), trackingRunner, selfWorker);
                    Assert.fail("worker self-witness must not bypass via alias executionId for "
                            + selfWorker.getId());
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                            expected.getErrorCode());
                }
            }
            Assert.assertFalse("self-witness must be rejected before running the witness command",
                    runnerInvoked.get());
            Assert.assertTrue(gw.listGateRuns("task-sod-bypass").isEmpty());

            try {
                gw.witnessRerun(WitnessRunSpec.builder()
                        .taskId("task-sod-bypass")
                        .executionId("exec-sod-bypass-alias")
                        .submissionId(sub.getSubmissionId())
                        .gateName("verify")
                        .command("verify")
                        .build(), trackingRunner, HarnessActor.worker("independent-witness-bypass"));
                Assert.fail("mismatched executionId must be rejected for an independent witness");
            } catch (HarnessValidationException expected) {
                Assert.assertTrue("unexpected message: " + expected.getMessage(),
                        expected.getMessage().contains("does not match the submission execution"));
            }
            Assert.assertFalse(runnerInvoked.get());

            GateRunRecord bound = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-sod-bypass")
                    .executionId("exec-sod-bypass-main")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.worker("independent-witness-bypass"));
            Assert.assertEquals("exec-sod-bypass-main", bound.getExecutionId());
            Assert.assertEquals(TaskStatus.DONE,
                    gw.completeTask("task-sod-bypass", sub.getSubmissionId(), owner).getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void nullCoverageScopeIsRejectedWhenFullCoverageIsRequiredOrTriggered() {
        HarnessContract base = witnessContract().build();
        HarnessCommandGateway gw = gateway("coverage-null", base);
        try {
            HarnessActor agent = HarnessActor.agent("agent-null-cov");
            HarnessActor owner = HarnessActor.owner("owner-null-cov");
            SubmissionRecord sub = submitSimple(gw, agent, "task-null-cov", "exec-null-cov");
            TaskRecord task = gw.getTask("task-null-cov");

            HarnessContract partialContract = witnessContract()
                    .affectedModule("mod-a")
                    .affectedModule("mod-b")
                    .globalCoverageTrigger("shared-contract")
                    .build();
            GovernanceReviewService partialService = new GovernanceReviewService(null, partialContract,
                    null, null, owner);
            GateRunRecord nullScope = currentBoundRun("gr-null-legacy", task, sub, null);
            partialService.validateCompletionGovernance(stateFor(task, sub, nullScope), task, sub);

            HarnessContract fullRequired = witnessContract()
                    .affectedModule("mod-a")
                    .requireFullCoverage(true)
                    .build();
            GovernanceReviewService fullService = new GovernanceReviewService(null, fullRequired,
                    null, null, owner);
            assertGateUnsatisfied("requires full coverage",
                    () -> fullService.validateCompletionGovernance(stateFor(task, sub, nullScope), task, sub));
            GateRunRecord fullRun = currentBoundRun("gr-null-full", task, sub, CoverageScope.FULL);
            fullService.validateCompletionGovernance(stateFor(task, sub, fullRun), task, sub);

            HarnessContract triggerContract = witnessContract()
                    .affectedModule("mod-a")
                    .affectedModule("shared-contract")
                    .globalCoverageTrigger("shared-contract")
                    .build();
            GovernanceReviewService triggerService = new GovernanceReviewService(null, triggerContract,
                    null, null, owner);
            assertGateUnsatisfied("global coverage trigger",
                    () -> triggerService.validateCompletionGovernance(stateFor(task, sub, nullScope), task, sub));
            triggerService.validateCompletionGovernance(stateFor(task, sub, fullRun), task, sub);
        } finally {
            gw.close();
        }

        // End-to-end: witnessRerun persists a null coverageScope as-is, and completion rejects it
        // under a contract that requires FULL coverage.
        HarnessContract fullRequired = witnessContract()
                .affectedModule("mod-a")
                .requireFullCoverage(true)
                .build();
        HarnessCommandGateway fullGw = gateway("coverage-null-full", fullRequired);
        try {
            HarnessActor agent = HarnessActor.agent("agent-null-full");
            SubmissionRecord sub = submitSimple(fullGw, agent, "task-null-full", "exec-null-full");
            GateRunRecord nullRun = fullGw.witnessRerun(WitnessRunSpec.builder()
                    .taskId("task-null-full")
                    .executionId("exec-null-full")
                    .submissionId(sub.getSubmissionId())
                    .gateName("verify")
                    .command("verify")
                    .build(), passingRunner(), HarnessActor.system("ci-witness"));
            Assert.assertNull(nullRun.getCoverageScope());
            try {
                fullGw.completeTask("task-null-full", sub.getSubmissionId(),
                        HarnessActor.owner("owner-null-full"));
                Assert.fail("null coverageScope must not satisfy a FULL-required contract");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                        expected.getErrorCode());
            }
        } finally {
            fullGw.close();
        }
    }
}
