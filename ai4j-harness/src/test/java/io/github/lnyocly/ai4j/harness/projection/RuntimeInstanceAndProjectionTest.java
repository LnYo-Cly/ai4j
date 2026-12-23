package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.BlockerExplanation;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.CoverageScope;
import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionFulfillment;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessRuleSpec;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.MutationReceipt;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunSpec;
import io.github.lnyocly.ai4j.harness.WitnessRunner;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.runtime.HostingCredentialRef;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRecord;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRegistryService;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeIsolationMode;
import io.github.lnyocly.ai4j.harness.runtime.RuntimePermissionMode;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Verifies typed {@link RuntimeInstanceRecord}, unified three-client projection view models,
 * {@link AttentionSummary}, watermarked {@link DossierSynthesisService}, {@link CapabilityAvailability},
 * {@link ReceiptFacets}, and {@link BlockerExplanation} across SQLite and {@link FileHarnessStore}.
 */
public class RuntimeInstanceAndProjectionTest {

    @Test
    public void runtimeInstancesProjectionsDossierAndFacetsWorkOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-proj-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-proj", "h-proj");
            try {
                runFullProjectionFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void runtimeInstancesProjectionsDossierAndFacetsWorkOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-proj-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runFullProjectionFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runFullProjectionFlow(HarnessStore store) {
        HarnessActor agent = HarnessActor.agent("agent-coder");
        HarnessActor human = HarnessActor.human("human-lead");

        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiredWitnessGate("ci-check")
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, agent);
        RuntimeInstanceRegistryService runtimeRegistry = new RuntimeInstanceRegistryService(gateway);
        HarnessProjectionService projectionService = new HarnessProjectionService(gateway);
        DossierSynthesisService dossierService = new DossierSynthesisService(gateway);

        // 1. Typed RuntimeInstanceRecord + HostingCredentialRef validation
        try {
            runtimeRegistry.registerInstance(RuntimeInstanceRecord.builder()
                    .instanceId("rti-bad-secret")
                    .scopeKey("proj-scope")
                    .runtimeKind("codex-cli")
                    .hostingCredential(HostingCredentialRef.builder()
                            .provider("openai")
                            .alias("sk-live-secret-12345678901234567890123456")
                            .build())
                    .build(), human);
            Assert.fail("Raw plaintext secret in HostingCredentialRef must be rejected");
        } catch (IllegalArgumentException expected) {
            // Expected
        }

        RuntimeInstanceRecord registered = runtimeRegistry.registerInstance(RuntimeInstanceRecord.builder()
                .instanceId("rti-worker-1")
                .scopeKey("proj-scope")
                .nodeId("node-dev-1")
                .displayName("Local Sandbox Runner")
                .runtimeKind("codex-cli")
                .model("gpt-5.4")
                .permissionMode(RuntimePermissionMode.WORKSPACE_WRITE)
                .isolationMode(RuntimeIsolationMode.ENFORCED)
                .maxConcurrentExecutions(2)
                .tags(Arrays.asList("java8", "sqlite"))
                .hostingCredential(HostingCredentialRef.builder()
                        .credentialRefId("cred_ref_01")
                        .provider("openai")
                        .alias("team-dev-key")
                        .envVarName("OPENAI_API_KEY")
                        .secretStoreKey("vault/ai4j/dev")
                        .build())
                .build(), human);
        Assert.assertEquals(RuntimePermissionMode.WORKSPACE_WRITE, registered.getPermissionMode());
        Assert.assertEquals(RuntimeIsolationMode.ENFORCED, registered.getIsolationMode());
        Assert.assertEquals(RuntimeInstanceRecord.Status.READY, registered.getStatus());

        RuntimeInstanceRecord busy = runtimeRegistry.heartbeat(
                registered.getInstanceId(), 2, null, agent);
        Assert.assertEquals(RuntimeInstanceRecord.Status.BUSY, busy.getStatus());
        Assert.assertEquals(2, busy.getActiveExecutions());

        // 2. Create Work + Tasks + Execution + Evidence + Submission + Escalations
        WorkRecord work = gateway.createWork("work_alpha", "proj-scope",
                "Convergence Track", "Deliver three-client projection parity", null, human);
        TaskRecord task1 = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("proj-scope")
                .workId(work.getWorkId())
                .title("Implement projection service")
                .goal("Unify GUI/TUI/CLI view models")
                .build(), human);
        gateway.attachTaskToWork(work.getWorkId(), task1.getTaskId(), human);

        ExecutionRecord exec1 = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task1.getTaskId())
                .scopeKey("proj-scope")
                .build(), agent);
        exec1 = gateway.claimExecution(exec1.getExecutionId(), "rti-worker-1", 60_000L);
        gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .scopeKey("proj-scope")
                .kind("unit_test")
                .location("target/surefire-reports/proj.txt")
                .summary("Projection tests passed")
                .build(), agent);
        SubmissionRecord sub1 = gateway.submitTask(task1.getTaskId(), exec1.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Projection ready")
                        .build(), agent);

        EscalationRecord esc1 = gateway.escalate(task1.getTaskId(), exec1.getExecutionId(),
                "Should we enable strict mode?", Arrays.asList("yes", "no"), "yes",
                "Architecture decision needed", human.getId(), agent);
        EscalationRecord esc2 = gateway.escalate(task1.getTaskId(), exec1.getExecutionId(),
                "Confirm release window", Arrays.asList("now", "later"), "now",
                "Release coordination", human.getId(), agent);
        gateway.answerEscalation(esc2.getEscalationId(), "Approved for now", "now", "Clear", human);

        // 3. Unified view models
        WorkViewModel workView = projectionService.projectWork(work.getWorkId(), human);
        Assert.assertNotNull(workView);
        Assert.assertEquals(1, workView.getTotalTasks());
        Assert.assertEquals(0, workView.getCompletedTasks());
        Assert.assertEquals(1, workView.getOpenEscalations());

        TaskViewModel taskViewForAgent = projectionService.projectTask(task1.getTaskId(), agent, true, false);
        Assert.assertNotNull(taskViewForAgent);
        Assert.assertEquals(1, taskViewForAgent.getEvidenceCount());
        Assert.assertEquals(1, taskViewForAgent.getOpenEscalationCount());
        Assert.assertEquals(Collections.singletonList("ci-check"), taskViewForAgent.getPendingWitnessGates());

        // CapabilityAvailability must explain WHY approve/consent/complete/sync are unavailable
        Map<String, CapabilityAvailability> caps = indexCapabilities(taskViewForAgent.getCapabilities());
        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_APPROVE).isAvailable());
        Assert.assertEquals("SELF_REVIEW_FORBIDDEN", caps.get(CapabilityEvaluator.ACTION_APPROVE).getReasonCode());
        Assert.assertNotNull(caps.get(CapabilityEvaluator.ACTION_APPROVE).getNextStep());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_CONSENT).isAvailable());
        Assert.assertEquals("HUMAN_ACTOR_REQUIRED", caps.get(CapabilityEvaluator.ACTION_CONSENT).getReasonCode());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN", caps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        // Authorized human viewing the same task with open escalation sees OPEN_ESCALATIONS
        TaskViewModel taskViewForHumanBlocked = projectionService.projectTask(task1.getTaskId(), human, true, false);
        Map<String, CapabilityAvailability> humanBlockedCaps = indexCapabilities(taskViewForHumanBlocked.getCapabilities());
        Assert.assertFalse(humanBlockedCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("OPEN_ESCALATIONS", humanBlockedCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_SYNC).isAvailable());
        Assert.assertEquals("GIT_INDEX_LOCKED", caps.get(CapabilityEvaluator.ACTION_SYNC).getReasonCode());

        // NeedsYou + AttentionSummary
        List<NeedsYouItem> needsYou = projectionService.projectNeedsYou("proj-scope");
        Assert.assertFalse(needsYou.isEmpty());
        boolean sawEscalation = false;
        boolean sawPendingReview = false;
        for (NeedsYouItem item : needsYou) {
            if (item.getKind() == NeedsYouItem.Kind.ESCALATION && esc1.getEscalationId().equals(item.getEntityRef())) {
                sawEscalation = true;
            }
            if (item.getKind() == NeedsYouItem.Kind.PENDING_REVIEW && sub1.getSubmissionId().equals(item.getEntityRef())) {
                sawPendingReview = true;
            }
        }
        Assert.assertTrue("NeedsYou must include open escalation", sawEscalation);
        Assert.assertTrue("NeedsYou must include pending review", sawPendingReview);

        AttentionSummary attention = projectionService.summarizeAttention("proj-scope");
        Assert.assertEquals(1, attention.getOpenEscalationCount());
        Assert.assertEquals(1L, attention.getAnsweredEscalationCount());
        Assert.assertTrue(attention.getTotalNeedsYouCount() >= 2);

        // WorkerViewModel, EvidenceViewModel, FleetViewModel
        List<WorkerViewModel> workers = projectionService.listWorkers("proj-scope");
        Assert.assertEquals(1, workers.size());
        Assert.assertEquals("rti-worker-1", workers.get(0).getInstanceId());
        Assert.assertEquals(RuntimePermissionMode.WORKSPACE_WRITE, workers.get(0).getPermissionMode());

        List<EvidenceViewModel> evidence = projectionService.listEvidence("proj-scope", task1.getTaskId());
        Assert.assertEquals(1, evidence.size());
        Assert.assertEquals("unit_test", evidence.get(0).getKind());

        FleetViewModel fleet = projectionService.projectFleet("proj-scope");
        Assert.assertEquals(1, fleet.getTotalRuntimeInstances());
        Assert.assertEquals(1, fleet.getBusyRuntimeInstances());
        Assert.assertEquals(2, fleet.getTotalCapacitySlots());

        // BlockerExplanation for BOTH Task and Work
        BlockerExplanation taskBlocker = projectionService.explainBlocker(task1.getTaskId());
        Assert.assertNotNull(taskBlocker);
        Assert.assertTrue(taskBlocker.isBlocked());

        BlockerExplanation workBlocker = projectionService.explainBlocker(work.getWorkId());
        Assert.assertNotNull(workBlocker);
        Assert.assertTrue(workBlocker.isBlocked());
        Assert.assertFalse(workBlocker.getBlockers().isEmpty());

        // 4. Watermarked DossierSynthesisService: bounded paging + optimistic watermark CAS
        gateway.recordFact(HarnessFactSpec.builder()
                .scopeKey("proj-scope")
                .taskId(task1.getTaskId())
                .statement("SQLite WAL mode enabled")
                .source("test")
                .build(), agent);
        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .scopeKey("proj-scope")
                .taskId(task1.getTaskId())
                .question("Which store for desktop?")
                .chosenOption("SQLite")
                .rationale("Zero-ops embedded WAL store")
                .build(), human);

        DossierSynthesisService.DossierSourcePage page1 = dossierService.pageSources("proj-scope", 0L, 2);
        Assert.assertEquals(2, page1.getItems().size());
        Assert.assertTrue("Expected bounded paging hasMore=true", page1.isHasMore());
        Assert.assertTrue(page1.getNextWatermark() > 0L);

        DossierSlotRecord slot1 = dossierService.upsertSlot("slot_overview", "proj-scope",
                work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                0L, 100L, "# Summary v1", Collections.singletonList(task1.getTaskId()), agent);
        Assert.assertEquals(100L, slot1.getWatermark());

        // Stale expectedWatermark MUST throw WATERMARK_CONFLICT
        try {
            dossierService.upsertSlot("slot_overview", "proj-scope",
                    work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                    50L, 200L, "# Stale update", Collections.singletonList(task1.getTaskId()), agent);
            Assert.fail("Stale expectedWatermark must throw WATERMARK_CONFLICT");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals("WATERMARK_CONFLICT", expected.getErrorCode());
        }

        DossierSlotRecord slot2 = dossierService.upsertSlot("slot_overview", "proj-scope",
                work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                100L, 200L, "# Summary v2", Collections.singletonList(task1.getTaskId()), agent);
        Assert.assertEquals(200L, slot2.getWatermark());
        Assert.assertEquals(2L, slot2.getVersion());

        // 5. Layered ReceiptFacets on MutationReceipt + backward-compatible 8-arg constructor
        MutationReceipt fenced = gateway.executeFencedMutation(
                "CUSTOM_NOTE", "note_1", "custom.note.recorded", null,
                gateway.currentWriterEpoch().getEpoch(), "idem-note-1",
                Collections.<String, Object>singletonMap("text", "hello"), human);
        Assert.assertTrue(fenced.isApplied());
        Assert.assertNotNull("MutationReceipt must carry layered ReceiptFacets", fenced.getFacets());
        ReceiptFacets facets = fenced.effectiveFacets();
        Assert.assertTrue(facets.isAccepted());
        Assert.assertTrue(facets.isDurable());
        Assert.assertTrue(facets.isProjected());
        Assert.assertTrue(facets.isCenterConfirmed());
        Assert.assertTrue(facets.isReplicaCaughtUp());
        Assert.assertTrue(facets.getRevision() > 0L);
        Assert.assertNotNull(facets.getCutDigest());

        // Backward-compatible 8-arg constructor still computes truthful effectiveFacets()
        MutationReceipt legacy = new MutationReceipt(MutationReceipt.Outcome.APPLIED, 7L,
                "TASK", "t_1", 2L, 1L, "k1", "ok");
        Assert.assertTrue(legacy.effectiveFacets().isDurable());
        Assert.assertEquals(7L, legacy.effectiveFacets().getRevision());

        // 6. F-06: When ALL completion prerequisites are satisfied, Agent/Worker/Unknown MUST see complete unavailable,
        //    while authorized Human/Owner sees complete available=true!
        gateway.answerEscalation(esc1.getEscalationId(), "Enable strict mode", "yes", "Decided", human);
        gateway.witnessRerun(WitnessRunSpec.builder()
                .gateName("ci-check")
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .submissionId(sub1.getSubmissionId())
                .command("mvn test")
                .build(), new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(0)
                        .passed(true)
                        .output("OK")
                        .summary("ci-check passed")
                        .build();
            }
        }, human);
        HarnessActor reviewer = HarnessActor.agent("agent-reviewer");
        gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .rationale("Reviewed cleanly")
                .build(), reviewer);
        gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .approved(true)
                .rationale("Approved by human lead")
                .build(), human);

        Map<String, CapabilityAvailability> readyAgentCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), agent, false, false).getCapabilities());
        Assert.assertFalse("Agent must NOT see complete as available",
                readyAgentCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyAgentCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyWorkerCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.worker("worker-1"), false, false)
                        .getCapabilities());
        Assert.assertFalse("Worker must NOT see complete as available",
                readyWorkerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyWorkerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyUnknownCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.unknown("spoofed"), false, false)
                        .getCapabilities());
        Assert.assertFalse("Unknown actor kind must fail closed on complete capability",
                readyUnknownCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyUnknownCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyHumanCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), human, false, false).getCapabilities());
        Assert.assertTrue("Authorized human must see complete available=true when prerequisites are met",
                readyHumanCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());

        Map<String, CapabilityAvailability> readyOwnerCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.owner("owner-1"), false, false)
                        .getCapabilities());
        Assert.assertTrue("Authorized owner must see complete available=true when prerequisites are met",
                readyOwnerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
    }

    @Test
    public void evidenceProjectionBindsGateRunCoverageOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-evidence-coverage-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-coverage", "h-coverage");
            try {
                runEvidenceCoverageFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void evidenceProjectionBindsGateRunCoverageOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-evidence-coverage-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runEvidenceCoverageFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runEvidenceCoverageFlow(HarnessStore store) {
        final String scope = "coverage-scope";
        HarnessActor agent = HarnessActor.agent("agent-coder");
        HarnessActor witness = HarnessActor.system("ci-witness");
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), agent);
        HarnessProjectionService projection = new HarnessProjectionService(gateway);

        gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-coverage").scopeKey(scope).title("Coverage projection").build(), agent);
        gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-coverage").taskId("task-coverage").scopeKey(scope).build(), agent);
        gateway.claimExecution("exec-coverage", "worker-1", 60_000L);
        gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .evidenceId("ev-manual").taskId("task-coverage").executionId("exec-coverage").scopeKey(scope)
                .kind("unit_test").location("target/surefire-reports").summary("unit tests passed")
                .build(), agent);
        SubmissionRecord submission = gateway.submitTask("task-coverage", "exec-coverage",
                HarnessSubmissionSpec.builder()
                        .completionClaim("ready")
                        .evidenceIds(Collections.singletonList("ev-manual"))
                        .build(), agent);

        GateRunRecord partial = gateway.witnessRerun(WitnessRunSpec.builder()
                .gateRunId("gr-partial").taskId("task-coverage").executionId("exec-coverage")
                .submissionId(submission.getSubmissionId()).gateName("da-partial").command("da run partial")
                .coverageScope(CoverageScope.PARTIAL)
                .coveredModules(Arrays.asList("ai4j-harness", "ai4j-cli", "ai4j-harness"))
                .build(), witnessRunner(0, true, "da witness PASS `partial` (exit=0) 3/3 cases"), witness);
        GateRunRecord full = gateway.witnessRerun(WitnessRunSpec.builder()
                .gateRunId("gr-full").taskId("task-coverage").executionId("exec-coverage")
                .submissionId(submission.getSubmissionId()).gateName("da-full").command("da run full")
                .coverageScope(CoverageScope.FULL)
                .coveredModules(Arrays.asList("ai4j-harness", "ai4j-cli", "ai4j-desktop"))
                .build(), witnessRunner(1, false, "da witness FAIL `full` (exit=1) 2/3 cases"), witness);
        GateRunRecord legacy = gateway.witnessRerun(WitnessRunSpec.builder()
                .gateRunId("gr-legacy").taskId("task-coverage").executionId("exec-coverage")
                .submissionId(submission.getSubmissionId()).gateName("legacy-gate").command("mvn test")
                .build(), witnessRunner(0, true,
                "legacy gate passed; plan mentions PARTIAL coverage of every module"), witness);

        // Persisted truth the projection must mirror.
        Assert.assertEquals(CoverageScope.PARTIAL, partial.getCoverageScope());
        Assert.assertEquals(Arrays.asList("ai4j-harness", "ai4j-cli"), partial.getCoveredModules());
        Assert.assertEquals(CoverageScope.FULL, full.getCoverageScope());
        Assert.assertEquals(1, full.getExitCode());
        Assert.assertNull(legacy.getCoverageScope());

        Map<String, EvidenceViewModel> byEvidenceId = indexEvidence(
                projection.listEvidence(scope, "task-coverage"));
        Assert.assertEquals(4, byEvidenceId.size());

        EvidenceViewModel partialView = byEvidenceId.get(partial.getEvidenceId());
        Assert.assertEquals(CoverageScope.PARTIAL, partialView.getCoverageScope());
        Assert.assertEquals(partial.getCoveredModules(), partialView.getCoveredModules());
        Assert.assertEquals(Integer.valueOf(0), partialView.getGateExitCode());

        EvidenceViewModel fullView = byEvidenceId.get(full.getEvidenceId());
        Assert.assertEquals(CoverageScope.FULL, fullView.getCoverageScope());
        Assert.assertEquals(full.getCoveredModules(), fullView.getCoveredModules());
        Assert.assertEquals(Integer.valueOf(1), fullView.getGateExitCode());

        // A run without coverage scope contributes its exit code only; summary text is never a source.
        EvidenceViewModel legacyView = byEvidenceId.get(legacy.getEvidenceId());
        Assert.assertNull(legacyView.getCoverageScope());
        Assert.assertNull(legacyView.getCoveredModules());
        Assert.assertEquals(Integer.valueOf(0), legacyView.getGateExitCode());

        // Evidence in the same task that no gate run references stays unbound.
        EvidenceViewModel manualView = byEvidenceId.get("ev-manual");
        Assert.assertNull(manualView.getCoverageScope());
        Assert.assertNull(manualView.getCoveredModules());
        Assert.assertNull(manualView.getGateExitCode());

        Map<String, EvidenceViewModel> scoped = indexEvidence(projection.listEvidence(scope, null));
        Assert.assertEquals(CoverageScope.PARTIAL, scoped.get(partial.getEvidenceId()).getCoverageScope());
        Assert.assertEquals(CoverageScope.FULL, scoped.get(full.getEvidenceId()).getCoverageScope());
        Assert.assertNull(scoped.get(legacy.getEvidenceId()).getCoverageScope());
        Assert.assertNull(scoped.get("ev-manual").getGateExitCode());
    }

    private static WitnessRunner witnessRunner(final int exitCode, final boolean passed, final String summary) {
        return new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(exitCode)
                        .passed(passed)
                        .output("output")
                        .summary(summary)
                        .build();
            }
        };
    }

    private static Map<String, EvidenceViewModel> indexEvidence(List<EvidenceViewModel> views) {
        Map<String, EvidenceViewModel> map = new LinkedHashMap<String, EvidenceViewModel>();
        for (EvidenceViewModel view : views) {
            map.put(view.getEvidenceId(), view);
        }
        return map;
    }

    @Test
    public void dossierSourcesSeparateActiveAndAuditAcrossStatusChangesOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-dossier-hyg-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-dossier", "h-dossier");
            try {
                runDossierSourceFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void dossierSourcesSeparateActiveAndAuditAcrossStatusChangesOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-dossier-hyg-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runDossierSourceFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runDossierSourceFlow(HarnessStore store) {
        final String scope = "dossier-hyg";
        HarnessActor human = HarnessActor.human("owner-dossier");
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), human);
        DossierSynthesisService dossier = new DossierSynthesisService(gateway);

        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-dossier-hyg").scopeKey(scope).title("Dossier source task").build(), human);

        gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-d-active").scopeKey(scope).statement("Active memory statement").source("test").build(), human);
        gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-d-sup").scopeKey(scope).statement("Superseded memory statement").source("test").build(), human);
        gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-d-inv").scopeKey(scope).statement("Invalidated memory statement").source("test").build(), human);

        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-d-active").scopeKey(scope).question("Current decision?").chosenOption("yes-current").build(), human);
        gateway.resolveDecision("dec-d-active", DecisionStatus.ACCEPTED, "ok", human);
        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-d-sup").scopeKey(scope).question("Supersede candidate?").chosenOption("sup-opt").build(), human);
        gateway.resolveDecision("dec-d-sup", DecisionStatus.ACCEPTED, "ok", human);
        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-d-fal").scopeKey(scope).question("Falsify candidate?").chosenOption("fal-opt")
                .claims(Collections.singletonList(DecisionClaim.builder()
                        .claimId("c1").statement("claim must hold").build()))
                .build(), human);
        gateway.resolveDecision("dec-d-fal", DecisionStatus.ACCEPTED, "ok", human);
        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-d-rej").scopeKey(scope).question("Reject candidate?").chosenOption("rej-opt").build(), human);

        gateway.promoteLesson("dec-d-active", lessonSpec("rule-d-active", "active-tool"), human);
        gateway.promoteLesson("dec-d-active", lessonSpec("rule-d-revoked", "revoked-tool"), human);
        gateway.promoteLesson("dec-d-sup", lessonSpec("rule-d-sup", "sup-tool"), human);
        gateway.promoteLesson("dec-d-fal", lessonSpec("rule-d-fal", "fal-tool"), human);

        Set<String> beforeKeys = itemKeys(dossier.pageSources(scope, 0L, 200).getItems());
        Assert.assertTrue(beforeKeys.contains("FACT:fact-d-sup"));
        Assert.assertTrue(beforeKeys.contains("DECISION:dec-d-sup"));
        Assert.assertTrue(beforeKeys.contains("DECISION:dec-d-fal"));
        Assert.assertTrue(beforeKeys.contains("DECISION:dec-d-rej"));
        Assert.assertTrue(beforeKeys.contains("RULE:rule-d-sup"));
        Assert.assertTrue(beforeKeys.contains("RULE:rule-d-fal"));
        Assert.assertTrue(beforeKeys.contains("RULE:rule-d-revoked"));

        // State transitions after creation: supersede, invalidate, supersede decision, falsify, reject, revoke rule.
        gateway.supersedeFact("fact-d-sup", HarnessFactSpec.builder()
                .factId("fact-d-replacement").scopeKey(scope)
                .statement("Replacement memory statement").source("test").build(), "newer", human);
        gateway.invalidateFact("fact-d-inv", "no longer true", human);
        markDecisionStatus(gateway, "dec-d-sup", DecisionStatus.SUPERSEDED);
        gateway.reckonDecision("dec-d-fal",
                Collections.singletonList(DecisionFulfillment.builder()
                        .claimId("c1").satisfied(false).notes("broken").observer(human).build()),
                false, "falsified without revoking rules", human);
        gateway.resolveDecision("dec-d-rej", DecisionStatus.REJECTED, "rejected", human);
        Assert.assertFalse(gateway.revokeLesson("rule-d-revoked", human).isEnabled());

        DossierSynthesisService.DossierSourcePage active = dossier.pageSources(scope, 0L, 200);
        DossierSynthesisService.DossierSourcePage activeExplicit = dossier.pageSources(scope, 0L, 200, false);
        DossierSynthesisService.DossierSourcePage audit = dossier.pageSources(scope, 0L, 200, true);

        Assert.assertEquals(active.getTotalMatching(), activeExplicit.getTotalMatching());
        Assert.assertEquals(itemKeys(active.getItems()), itemKeys(activeExplicit.getItems()));
        Assert.assertEquals("active knowledge must shrink while audit keeps full history",
                13, audit.getTotalMatching());
        Assert.assertEquals(5, active.getTotalMatching());

        Set<String> activeKeys = itemKeys(active.getItems());
        Assert.assertEquals(new LinkedHashSet<String>(Arrays.asList(
                "TASK:task-dossier-hyg",
                "FACT:fact-d-active", "FACT:fact-d-replacement",
                "DECISION:dec-d-active",
                "RULE:rule-d-active")), activeKeys);
        Set<String> auditKeys = itemKeys(audit.getItems());
        Assert.assertTrue(auditKeys.containsAll(activeKeys));
        Assert.assertTrue(auditKeys.containsAll(Arrays.asList(
                "FACT:fact-d-sup", "FACT:fact-d-inv",
                "DECISION:dec-d-sup", "DECISION:dec-d-fal", "DECISION:dec-d-rej",
                "RULE:rule-d-sup", "RULE:rule-d-fal", "RULE:rule-d-revoked")));

        // Bounded pagination reports active-only totals/hasMore in active mode and full totals in audit mode.
        DossierSynthesisService.DossierSourcePage activePage = dossier.pageSources(scope, 0L, 2);
        Assert.assertEquals(2, activePage.getItems().size());
        Assert.assertTrue(activePage.isHasMore());
        Assert.assertEquals(active.getTotalMatching(), activePage.getTotalMatching());
        Assert.assertTrue(activePage.getNextWatermark() > 0L);
        Assert.assertTrue(activeKeys.containsAll(itemKeys(activePage.getItems())));

        DossierSynthesisService.DossierSourcePage auditPage = dossier.pageSources(scope, 0L, 2, true);
        Assert.assertEquals(2, auditPage.getItems().size());
        Assert.assertTrue(auditPage.isHasMore());
        Assert.assertEquals(audit.getTotalMatching(), auditPage.getTotalMatching());

        // Append-only source ledger is untouched and inactive rules were not disabled to fake filtering.
        Assert.assertEquals(4, gateway.listFactsInScope(scope).size());
        Assert.assertEquals(4, gateway.listDecisionsInScope(scope).size());
        List<HarnessRule> allRules = gateway.listLearnedRulesInScope(scope);
        Assert.assertEquals(4, allRules.size());
        for (HarnessRule r : allRules) {
            if ("rule-d-sup".equals(r.getRuleId()) || "rule-d-fal".equals(r.getRuleId())) {
                Assert.assertTrue("rule disabled only in source view must stay enabled in ledger", r.isEnabled());
            }
        }
        Assert.assertNotNull(task);
    }

    private static HarnessRuleSpec lessonSpec(String ruleId, String payload) {
        return HarnessRuleSpec.builder()
                .ruleId(ruleId).kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL).payload(payload).build();
    }

    private static Set<String> itemKeys(List<DossierSynthesisService.DossierSourceItem> items) {
        Set<String> keys = new LinkedHashSet<String>();
        for (DossierSynthesisService.DossierSourceItem item : items) {
            keys.add(item.getEntityType() + ":" + item.getEntityId());
        }
        return keys;
    }

    private static void markDecisionStatus(final HarnessCommandGateway gateway,
                                           final String decisionId,
                                           final DecisionStatus status) {
        gateway.incrementalStore().inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, decisionId);
                DecisionRecord decision = row.decode(DecisionRecord.class);
                decision.setStatus(status);
                decision.setVersion(Math.max(1L, decision.getVersion()) + 1L);
                HarnessEntityRecord updated = HarnessEntityIndex.fromDecision(
                        ctx.getTenantId(), ctx.getHarnessId(), decision);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                ctx.appendEvent("decision.superseded", HarnessEntityIndex.TYPE_DECISION, decisionId,
                        updated.getEntityVersion(), "human:owner-dossier",
                        Collections.<String, Object>singletonMap("status", status.name()),
                        updated.getPayloadJson(), null);
                return null;
            }
        });
    }

    private static Map<String, CapabilityAvailability> indexCapabilities(List<CapabilityAvailability> list) {
        Map<String, CapabilityAvailability> map = new LinkedHashMap<String, CapabilityAvailability>();
        for (CapabilityAvailability item : list) {
            map.put(item.getAction(), item);
        }
        return map;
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
