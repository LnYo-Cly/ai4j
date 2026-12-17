package io.github.lnyocly.ai4j.harness;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Security negative & invariant tests for {@link ActorKind}, {@link HarnessActor},
 * fail-closed {@link HarnessContract}, {@link PresetHarnessContract}, and
 * submitter/reviewer/approver separation.
 */
public class HarnessActorFailClosedTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-actor-fail-closed-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    private FileHarnessStore newFileStore(String name) {
        return new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve(name))
                .harnessId(name)
                .build());
    }

    @Test
    public void actorKindParsingAndJsonDeserializationFailClosedToUnknown() throws Exception {
        Assert.assertEquals(ActorKind.HUMAN, ActorKind.fromString("human"));
        Assert.assertEquals(ActorKind.HUMAN, ActorKind.fromString("  HUMAN "));
        Assert.assertEquals(ActorKind.OWNER, ActorKind.fromString("OWNER"));
        Assert.assertEquals(ActorKind.AGENT, ActorKind.fromString("agent"));
        Assert.assertEquals(ActorKind.WORKER, ActorKind.fromString("worker"));
        Assert.assertEquals(ActorKind.SYSTEM, ActorKind.fromString("system"));

        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString(null));
        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString(""));
        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString("   "));
        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString("admin"));
        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString("superuser"));
        Assert.assertEquals(ActorKind.UNKNOWN, ActorKind.fromString("unknown"));

        // Static factories preserve wire format and enum resolution
        HarnessActor human = HarnessActor.human("alice");
        Assert.assertEquals("human", human.getKind());
        Assert.assertEquals(ActorKind.HUMAN, human.resolveKind());
        Assert.assertTrue(human.isHuman());
        Assert.assertTrue(human.isHumanOrOwner());
        Assert.assertFalse(human.isUnknown());

        ObjectMapper standardMapper = new ObjectMapper();
        String[] badJsonPayloads = new String[]{
                "{\"id\":\"x\"}",
                "{\"kind\":null,\"id\":\"x\"}",
                "{\"kind\":\"\",\"id\":\"x\"}",
                "{\"kind\":\"   \",\"id\":\"x\"}",
                "{\"kind\":\"admin\",\"id\":\"x\"}",
                "{\"kind\":\"root\",\"id\":\"x\"}",
                "{\"kind\":\"unknown\",\"id\":\"x\"}"
        };
        for (String payload : badJsonPayloads) {
            HarnessActor viaHarnessJson = HarnessJson.fromJson(payload, HarnessActor.class);
            HarnessActor viaStandardJackson = standardMapper.readValue(payload, HarnessActor.class);
            for (HarnessActor actor : Arrays.asList(viaHarnessJson, viaStandardJackson)) {
                Assert.assertNotNull(actor);
                Assert.assertEquals(ActorKind.UNKNOWN, actor.resolveKind());
                Assert.assertTrue(actor.isUnknown());
                Assert.assertFalse(actor.isHuman());
                Assert.assertFalse(actor.isOwner());
                Assert.assertFalse(actor.isHumanOrOwner());
                Assert.assertFalse(actor.isSystem());
                Assert.assertFalse(actor.isAgent());
                Assert.assertFalse(actor.isWorker());
                Assert.assertFalse(actor.isPrivilegedSupervisor(true));
                Assert.assertFalse(actor.isPrivilegedSupervisor(false));
            }
        }

        // Standard Jackson serialization must stay clean (no derived predicate fields leaked)
        String serialized = standardMapper.writeValueAsString(HarnessActor.owner("alice"));
        Assert.assertTrue(serialized.contains("\"kind\":\"owner\""));
        Assert.assertFalse(serialized.contains("\"actorKind\""));
        Assert.assertFalse(serialized.contains("\"humanOrOwner\""));
        Assert.assertFalse(serialized.contains("\"unknown\""));
    }

    @Test
    public void harnessContractDefaultBuilderAndPresetRejectAllNonWhitelistedActors() {
        HarnessContract defaultInterface = new HarnessContract() {
        };
        HarnessContract defaultBuilt = HarnessContract.builder().build();
        HarnessContract humanOnlyBuilt = HarnessContract.builder()
                .allowSystemApproval(false)
                .allowSystemCompletion(false)
                .allowSystemReconciliation(false)
                .allowSystemPromotion(false)
                .build();
        PresetHarnessContract presetContract = PresetHarnessContract.builder()
                .base(defaultBuilt)
                .preset("strict", b -> b.requiresApprovedReview(true))
                .build();

        List<HarnessActor> forbidden = Arrays.asList(
                null,
                HarnessActor.agent("coder-1"),
                HarnessActor.worker("worker-1"),
                HarnessActor.unknown("mystery-1"),
                HarnessActor.builder().kind(null).id("null-kind").build(),
                HarnessActor.builder().kind("").id("empty-kind").build(),
                HarnessActor.builder().kind("   ").id("blank-kind").build(),
                HarnessActor.builder().kind("admin").id("fake-admin").build(),
                HarnessActor.builder().kind("reviewer").id("fake-reviewer").build(),
                HarnessJson.fromJson("{\"kind\":\"elevated\",\"id\":\"spoof\"}", HarnessActor.class)
        );

        SubmissionRecord sub = SubmissionRecord.builder().submissionId("sub-1").build();
        ExecutionRecord exec = ExecutionRecord.builder().executionId("exe-1").build();
        ToolInvocationRecord inv = ToolInvocationRecord.builder().invocationId("inv-1").build();

        for (HarnessContract contract : Arrays.asList(defaultInterface, defaultBuilt, humanOnlyBuilt, presetContract)) {
            for (HarnessActor actor : forbidden) {
                Assert.assertFalse("mayApprove must reject " + actor, contract.mayApprove(actor, sub));
                Assert.assertFalse("mayComplete must reject " + actor, contract.mayComplete(actor, sub));
                Assert.assertFalse("mayReconcile must reject " + actor,
                        contract.mayReconcile(actor, exec, ExecutionStatus.SUCCEEDED));
                Assert.assertFalse("mayReconcileToolInvocation must reject " + actor,
                        contract.mayReconcileToolInvocation(actor, inv, ToolInvocationStatus.SUCCEEDED));
                Assert.assertFalse("mayPromoteLesson must reject " + actor, contract.mayPromoteLesson(actor));
            }
            // Human and owner are always allowed
            for (HarnessActor allowed : Arrays.asList(HarnessActor.human("alice"), HarnessActor.owner("bob"))) {
                Assert.assertTrue(contract.mayApprove(allowed, sub));
                Assert.assertTrue(contract.mayComplete(allowed, sub));
                Assert.assertTrue(contract.mayReconcile(allowed, exec, ExecutionStatus.SUCCEEDED));
                Assert.assertTrue(contract.mayReconcileToolInvocation(allowed, inv, ToolInvocationStatus.SUCCEEDED));
                Assert.assertTrue(contract.mayPromoteLesson(allowed));
            }
        }

        // System actor respects explicit allowSystem* flags
        HarnessActor sys = HarnessActor.system("orchestrator");
        Assert.assertTrue(defaultInterface.mayApprove(sys, sub));
        Assert.assertTrue(defaultBuilt.mayApprove(sys, sub));
        Assert.assertTrue(defaultBuilt.mayComplete(sys, sub));
        Assert.assertTrue(defaultBuilt.mayReconcile(sys, exec, ExecutionStatus.SUCCEEDED));
        Assert.assertTrue(defaultBuilt.mayReconcileToolInvocation(sys, inv, ToolInvocationStatus.SUCCEEDED));
        Assert.assertFalse(defaultBuilt.mayPromoteLesson(sys));

        Assert.assertFalse(humanOnlyBuilt.mayApprove(sys, sub));
        Assert.assertFalse(humanOnlyBuilt.mayComplete(sys, sub));
        Assert.assertFalse(humanOnlyBuilt.mayReconcile(sys, exec, ExecutionStatus.SUCCEEDED));
        Assert.assertFalse(humanOnlyBuilt.mayReconcileToolInvocation(sys, inv, ToolInvocationStatus.SUCCEEDED));
        Assert.assertFalse(humanOnlyBuilt.mayPromoteLesson(sys));
    }

    @Test
    public void gatewayGovernanceOperationsFailClosedForWorkerAndUnknownActors() {
        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresCompletionEvidence(false)
                .build();
        HarnessCommandGateway gw = new HarnessCommandGateway(
                newFileStore("gateway-fail-closed"), contract, HarnessActor.agent("coder"));
        try {
            HarnessActor coder = HarnessActor.agent("coder");
            HarnessActor owner = HarnessActor.owner("alice");
            HarnessActor worker = HarnessActor.worker("worker-node-1");
            HarnessActor unknown = HarnessActor.builder().kind("bogus").id("spoof-1").build();

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-fc").title("Fail-closed governance").build(), coder);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-fc").taskId(task.getTaskId()).build(), coder);
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-node-1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("ok")
                    .build());

            // Worker and unknown cannot force task into IN_REVIEW directly
            for (HarnessActor bad : Arrays.asList(worker, unknown)) {
                assertThrowsValidation(() -> gw.transitionTask(task.getTaskId(), TaskStatus.IN_REVIEW, "bypass", bad));
            }

            // Decision resolution, escalation ruling, steer all reject worker & unknown
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-fc").taskId(task.getTaskId()).question("Ship?").build(), coder);
            EscalationRecord esc = gw.escalate(HarnessEscalateSpec.builder()
                    .escalationId("esc-fc").taskId(task.getTaskId()).question("Proceed?").build(), coder);
            for (HarnessActor bad : Arrays.asList(worker, unknown)) {
                assertThrowsValidation(() -> gw.resolveDecision(dec.getDecisionId(), DecisionStatus.ACCEPTED, "ok", bad));
                assertThrowsValidation(() -> gw.answerEscalation(esc.getEscalationId(), "yes", null, "ok", bad));
                assertThrowsValidation(() -> gw.amendDecision(dec.getDecisionId(),
                        HarnessDecisionSpec.builder().rationale("tamper").build(), "tamper", bad));
                assertThrowsValidation(() -> gw.reckonDecision(dec.getDecisionId(), null, false, "tamper", bad));
            }

            // Submit task properly
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("ready").build(), coder);

            // Worker and unknown cannot review, consent, or complete
            for (HarnessActor bad : Arrays.asList(worker, unknown)) {
                assertThrowsValidation(() -> gw.reviewSubmission(
                        sub.getSubmissionId(), ReviewVerdict.APPROVED, "lgtm", "nope", bad));
                assertThrowsValidation(() -> gw.submitExecutionReview(ExecutionReviewSpec.builder()
                        .submissionId(sub.getSubmissionId())
                        .submissionDigest(sub.getSubmissionDigest())
                        .verdict(ReviewVerdict.APPROVED)
                        .build(), bad));
                assertThrowsValidation(() -> gw.reviewConsent(ContentPinnedConsentSpec.builder()
                        .submissionId(sub.getSubmissionId())
                        .submissionDigest(sub.getSubmissionDigest())
                        .approved(true)
                        .build(), bad));
            }

            // Independent review succeeds, then worker & unknown STILL cannot complete
            gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "clean", "ok",
                    HarnessActor.human("reviewer-bob"));
            for (HarnessActor bad : Arrays.asList(coder, worker, unknown)) {
                assertThrowsValidation(() -> gw.completeTask(task.getTaskId(), sub.getSubmissionId(), bad));
            }

            // Unknown actor rejected on witnessRerun; worker("host-witness") still allowed
            assertThrowsValidation(() -> gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId(task.getTaskId()).executionId(exec.getExecutionId())
                    .submissionId(sub.getSubmissionId()).gateName("verify").command("echo ok").build(),
                    req -> WitnessResult.builder().exitCode(0).passed(true).summary("ok").build(),
                    unknown));

            // Verified owner completes cleanly
            TaskRecord done = gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void submitterReviewerApproverSeparationCannotBeBypassedByUnknownOrWorkerKinds() {
        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .build();
        HarnessCommandGateway gw = new HarnessCommandGateway(
                newFileStore("separation-check"), contract, HarnessActor.agent("alice"));
        try {
            HarnessActor submitter = HarnessActor.human("alice");
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-sep").title("Separation invariant").build(), submitter);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-sep").taskId(task.getTaskId()).agentId("alice").build(), submitter);
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "alice", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("self work").build(), submitter);

            // Before an independent review is APPROVED, the submitter/owner cannot self-consent or self-complete.
            try {
                gw.reviewConsent(ContentPinnedConsentSpec.builder()
                        .submissionId(sub.getSubmissionId())
                        .submissionDigest(sub.getSubmissionDigest())
                        .approved(true)
                        .build(), HarnessActor.owner("alice"));
                Assert.fail("owner self-consent before independent review must be rejected");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, expected.getErrorCode());
            }
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), HarnessActor.owner("alice"));
                Assert.fail("owner self-complete before independent review must be rejected");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, expected.getErrorCode());
            }

            // Attempt self-review disguised under worker, unknown, spoofed prefix, and owner kinds
            List<HarnessActor> disguisedSelfActors = Arrays.asList(
                    HarnessActor.worker("alice"),
                    HarnessActor.unknown("alice"),
                    HarnessActor.builder().kind("spoof").id("spoof:alice").build(),
                    HarnessActor.builder().kind("bogus").id("unknown:alice").build(),
                    HarnessActor.owner("alice"),
                    HarnessActor.owner("human:alice")
            );
            for (HarnessActor spoof : disguisedSelfActors) {
                try {
                    gw.submitExecutionReview(ExecutionReviewSpec.builder()
                            .submissionId(sub.getSubmissionId())
                            .submissionDigest(sub.getSubmissionDigest())
                            .verdict(ReviewVerdict.APPROVED)
                            .build(), spoof);
                    Assert.fail("self-review must be rejected for " + spoof);
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                            expected.getErrorCode());
                }
            }

            // Independent reviewer approves
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("independent pass")
                    .build(), HarnessActor.human("bob"));

            // Execution Agent/Worker identities can never sign ContentPinnedConsent.
            for (HarnessActor nonHuman : Arrays.asList(
                    HarnessActor.agent("alice"), HarnessActor.worker("alice"))) {
                try {
                    gw.reviewConsent(ContentPinnedConsentSpec.builder()
                            .submissionId(sub.getSubmissionId())
                            .submissionDigest(sub.getSubmissionDigest())
                            .approved(true)
                            .build(), nonHuman);
                    Assert.fail("agent/worker must never sign consent: " + nonHuman);
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(GovernanceReviewService.ERROR_CONSENT_AGENT_FORBIDDEN,
                            expected.getErrorCode());
                }
            }

            // After independent review APPROVED, the human task owner (even when submitter)
            // may sign ContentPinnedConsent and complete the task themselves.
            ContentPinnedConsentRecord consent = gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .approved(true)
                    .build(), HarnessActor.owner("alice"));
            Assert.assertTrue(consent.isApproved());
            TaskRecord done = gw.completeTask(task.getTaskId(), sub.getSubmissionId(), HarnessActor.owner("alice"));
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void humanOwnerCanCompleteAfterIndependentLegacyReviewWhileBlockingSelfReviewAndAgentSelfComplete() {
        HarnessContract defaultLegacyContract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(false)
                .requiresCompletionEvidence(false)
                .build();
        HarnessCommandGateway gw = new HarnessCommandGateway(
                newFileStore("legacy-owner-complete"), defaultLegacyContract, HarnessActor.agent("default-agent"));
        try {
            HarnessActor alice = HarnessActor.human("alice@example.internal");
            HarnessActor bobReviewer = HarnessActor.human("bob-reviewer");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-legacy-owner").title("Owner completion after independent review").build(), alice);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-legacy-owner").taskId(task.getTaskId()).build(), alice);
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("built")
                    .build());
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("ready").build(), alice);

            // Submitter still cannot self-review or complete before independent review
            try {
                gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "self", "nope",
                        HarnessActor.owner("alice@example.internal"));
                Assert.fail("self-review must remain forbidden in legacy review mode");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, expected.getErrorCode());
            }
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), alice);
                Assert.fail("self-completion without independent review must remain forbidden");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, expected.getErrorCode());
            }

            // Independent reviewer approves
            gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "clean", "Approved", bobReviewer);

            // Non-human principals are still rejected fail-closed by mayComplete
            for (HarnessActor bad : Arrays.asList(
                    HarnessActor.agent("coder"),
                    HarnessActor.worker("worker-1"),
                    HarnessActor.unknown("spoof"))) {
                assertThrowsValidation(() -> gw.completeTask(task.getTaskId(), sub.getSubmissionId(), bad));
            }

            // Human owner/submitter can now finalize completion cleanly
            TaskRecord done = gw.completeTask(task.getTaskId(), sub.getSubmissionId(), alice);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }

        // Even if a custom contract widens mayComplete while requiresApprovedReview=true,
        // an agent submitter still cannot self-complete after an independent legacy review.
        HarnessContract permissiveMayComplete = new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean mayComplete(HarnessActor actor, SubmissionRecord submission) {
                return actor != null;
            }
        };
        HarnessCommandGateway agentGw = new HarnessCommandGateway(
                newFileStore("legacy-agent-blocked"), permissiveMayComplete, HarnessActor.agent("coder"));
        try {
            HarnessActor coder = HarnessActor.agent("coder");
            TaskRecord task = agentGw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-agent-self-block").title("Agent self-complete blocked").build(), coder);
            ExecutionRecord exec = agentGw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-agent-self-block").taskId(task.getTaskId()).agentId("coder").build(), coder);
            ExecutionRecord claimed = agentGw.claimExecution(exec.getExecutionId(), "worker-2", 60_000L);
            agentGw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("ok")
                    .build());
            SubmissionRecord sub = agentGw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("ready").build(), coder);
            agentGw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                    HarnessActor.human("reviewer-bob"));
            try {
                agentGw.completeTask(task.getTaskId(), sub.getSubmissionId(), coder);
                Assert.fail("agent submitter must not self-complete when review governance is active");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, expected.getErrorCode());
            }
        } finally {
            agentGw.close();
        }
    }

    @Test
    public void unreviewedDirectWorkflowAllowsZeroSquadAndSoloHumanWhileDefaultContractStaysFailClosed() {
        // 1. CLI zero-squad standard contract (requiresApprovedReview=false, requiresContentPinnedConsent=false,
        //    requiresIndependentReview inherited default true, mayComplete explicitly allows direct execution)
        HarnessContract zeroSquadContract = new HarnessContract() {
            @Override
            public boolean requiresApprovedReview(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresContentPinnedConsent(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean mayComplete(HarnessActor actor, SubmissionRecord submission) {
                return actor != null;
            }
        };
        HarnessCommandGateway zeroSquadGw = new HarnessCommandGateway(
                newFileStore("zero-squad-direct"), zeroSquadContract, HarnessActor.agent("ai4j-agent"));
        try {
            HarnessActor primary = HarnessActor.agent("ai4j-agent");
            TaskRecord task = zeroSquadGw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-zero-squad").title("Zero-squad direct task").build(), primary);
            ExecutionRecord exec = zeroSquadGw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-zero-squad").taskId(task.getTaskId()).agentId("ai4j-agent").build(), primary);
            ExecutionRecord claimed = zeroSquadGw.claimExecution(exec.getExecutionId(), "local:ai4j-agent", 60_000L);
            zeroSquadGw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = zeroSquadGw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("direct done").build(), primary);
            TaskRecord done = zeroSquadGw.completeTask(task.getTaskId(), sub.getSubmissionId(), primary);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            zeroSquadGw.close();
        }

        // 2. Default HarnessContract with review/consent disabled: still fail-closed for agent/worker/unknown,
        //    while allowing solo human direct completion cleanly.
        HarnessContract soloHumanContract = HarnessContract.builder()
                .requiresApprovedReview(false)
                .requiresContentPinnedConsent(false)
                .requiresCompletionEvidence(false)
                .build();
        HarnessCommandGateway soloGw = new HarnessCommandGateway(
                newFileStore("solo-human-direct"), soloHumanContract, HarnessActor.agent("ai4j-agent"));
        try {
            HarnessActor soloHuman = HarnessActor.human("solo-alice");
            TaskRecord task = soloGw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-solo-human").title("Solo human direct task").build(), soloHuman);
            ExecutionRecord exec = soloGw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-solo-human").taskId(task.getTaskId()).build(), soloHuman);
            ExecutionRecord claimed = soloGw.claimExecution(exec.getExecutionId(), "worker-solo", 60_000L);
            soloGw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = soloGw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("solo done").build(), soloHuman);

            for (HarnessActor bad : Arrays.asList(
                    HarnessActor.agent("ai4j-agent"),
                    HarnessActor.worker("worker-solo"),
                    HarnessActor.unknown("spoof"))) {
                assertThrowsValidation(() -> soloGw.completeTask(task.getTaskId(), sub.getSubmissionId(), bad));
            }
            TaskRecord done = soloGw.completeTask(task.getTaskId(), sub.getSubmissionId(), soloHuman);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            soloGw.close();
        }
    }

    private static void assertThrowsValidation(Runnable action) {
        try {
            action.run();
            Assert.fail("Expected HarnessValidationException");
        } catch (HarnessValidationException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
